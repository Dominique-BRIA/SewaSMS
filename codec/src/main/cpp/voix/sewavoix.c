// Un message vocal en quelques SMS.
//
// Opus 1.6.1 contient de quoi réparer un appel coupé : DRED décrit la voix en très peu de bits, FARGAN la reconstruit.
// Ici, les mêmes outils portent un message entier. Le découpage suit dnn/dred_encoder.c et dnn/fargan_demo.c d'Opus.
//
// Format : version et qualité (1 octet), nombre de blocs de 40 ms (2 octets), puis le code arithmétique, du dernier bloc au premier.
#include "sewavoix.h"

#include <math.h>
#include <stdlib.h>
#include <string.h>

#include "celt/entdec.h"
#include "celt/entenc.h"
#include "celt/laplace.h"
#include "dred_rdovae_constants.h"
#include "dred_rdovae_dec.h"
#include "dred_rdovae_enc.h"
#include "dred_rdovae_stats_data.h"
#include "fargan.h"
#include "lpcnet.h"
#include "lpcnet_private.h"
#include "os_support.h"

#define VERSION 1
#define ENTETE 3
#define TRAME 160
#define PAIRE (2 * TRAME)

// ---------------------------------------------------------------- Préparation du son

static int croissant(const void *a, const void *b) {
  const float x = *(const float *)a, y = *(const float *)b;
  return (x > y) - (x < y);
}

// Enlève le grondement et les silences du début et de la fin, puis règle le volume. Rend la nouvelle longueur.
static int preparer(const int16_t *pcm, int n, float *son) {
  float x1 = 0, y1 = 0;
  for (int i = 0; i < n; i++) {
    const float x = pcm[i];
    y1 = x - x1 + 0.976f * y1;  // passe-haut vers 60 Hz
    x1 = x;
    son[i] = y1;
  }
  const int nt = n / PAIRE;
  if (nt < 5) return 0;
  float *e = malloc(2 * nt * sizeof(float)), *tri = e + nt;
  if (!e) return -1;
  for (int t = 0; t < nt; t++) {
    float s = 1e-3f;
    for (int i = 0; i < PAIRE; i++) s += son[t * PAIRE + i] * son[t * PAIRE + i];
    e[t] = tri[t] = 10 * log10f(s / PAIRE / (32768.f * 32768.f));
  }
  qsort(tri, nt, sizeof(float), croissant);
  const float fond = tri[nt / 10], voix = tri[nt * 19 / 20];
  int debut = 0, fin = nt;
  if (voix < -65) fin = 0;
  else if (voix - fond > 15) {
    const float seuil = fmaxf(fond + 6, voix - 35);
    while (debut < fin && e[debut] < seuil) debut++;
    while (fin > debut && e[fin - 1] < seuil) fin--;
    debut = IMAX(0, debut - 6);
    fin = IMIN(nt, fin + 8);
  }
  // Volume : la moyenne des passages parlés est ramenée à -20 dB, sans saturer.
  double p = 0;
  int np = 0;
  for (int t = debut; t < fin; t++) if (e[t] > voix - 20) {
    p += powf(10, e[t] / 10);
    np++;
  }
  free(e);
  if (np == 0) return 0;
  const int l = (fin - debut) * PAIRE;
  memmove(son, son + debut * PAIRE, l * sizeof(float));
  float gain = 0.1f / sqrtf((float)(p / np));
  int histo[256] = {0}, au_dessus = 0, h = 255;
  for (int i = 0; i < l; i++) histo[IMIN(255, (int)(fabsf(son[i]) / 128))]++;
  for (; h > 0 && au_dessus + histo[h] < l / 2000; h--) au_dessus += histo[h];
  gain = fminf(fminf(gain, 31000.f / ((h + 1) * 128)), 60);
  for (int i = 0; i < l; i++) son[i] = fmaxf(-32000, fminf(32000, son[i] * gain));
  return l;
}

// ---------------------------------------------------------------- Compression

static void coder(ec_enc *ec, const float *x, const opus_uint8 *echelle, const opus_uint8 *zone, const opus_uint8 *r, const opus_uint8 *p0, int dim) {
  for (int i = 0; i < dim; i++) {
    if (r[i] == 0 || p0[i] == 255) continue;
    const float delta = zone[i] / 256.f, xq = x[i] * echelle[i] / 256.f;
    ec_laplace_encode_p0(ec, (int)floorf(.5f + xq - delta * tanhf(xq / (delta + .1f))), p0[i] << 7, r[i] << 7);
  }
}

static int ecrire(const float *latents, const float *etat, int blocs, int q, uint8_t *sortie, int max) {
  ec_enc ec;
  if (max <= ENTETE + 8) return -1;
  sortie[0] = VERSION << 4 | q;
  sortie[1] = blocs >> 8;
  sortie[2] = blocs;
  ec_enc_init(&ec, sortie + ENTETE, max - ENTETE);
  int o = q * DRED_STATE_DIM;
  coder(&ec, etat, dred_state_quant_scales_q8 + o, dred_state_dead_zone_q8 + o, dred_state_r_q8 + o, dred_state_p0_q8 + o, DRED_STATE_DIM);
  o = q * DRED_LATENT_DIM;
  for (int b = blocs - 1; b >= 0; b--)
    coder(&ec, latents + b * DRED_LATENT_DIM, dred_latent_quant_scales_q8 + o, dred_latent_dead_zone_q8 + o, dred_latent_r_q8 + o, dred_latent_p0_q8 + o, DRED_LATENT_DIM);
  const int taille = (ec_tell(&ec) + 7) / 8;
  if (taille > max - ENTETE) return -1;
  ec_enc_shrink(&ec, taille);
  ec_enc_done(&ec);
  return ec_get_error(&ec) ? -1 : ENTETE + taille;
}

int sewavoix_encoder(const int16_t *pcm, int n, int q, int capacite, int surcout, uint8_t *sortie, int max) {
  if (n <= 0 || q < 0 || q > 15) return -1;
  n = IMIN(n, SEWAVOIX_BLOCS_MAX * SEWAVOIX_BLOC);
  // Un bloc de silence en plus : la dernière syllabe ne doit pas être coupée.
  float *son = calloc(n + 2 * SEWAVOIX_BLOC, sizeof(float));
  RDOVAEEnc modele;
  RDOVAEEncState *rdo = calloc(1, sizeof(*rdo));
  LPCNetEncState *analyse = calloc(1, sizeof(*analyse));
  float *latents = NULL;
  int taille = -1;
  if (!son || !rdo || !analyse || init_rdovaeenc(&modele, rdovaeenc_arrays) != 0) goto fin;
  const int l = preparer(pcm, n, son);
  if (l <= 0) {
    taille = l;
    goto fin;
  }
  const int blocs = IMIN((l + SEWAVOIX_BLOC - 1) / SEWAVOIX_BLOC, SEWAVOIX_BLOCS_MAX);
  latents = malloc(blocs * DRED_LATENT_DIM * sizeof(float));
  if (!latents) goto fin;
  memset(son + l, 0, (n + 2 * SEWAVOIX_BLOC - l) * sizeof(float));
  lpcnet_encoder_init(analyse);
  float etat[DRED_STATE_DIM];
  for (int p = 0; p < 2 * blocs; p++) {
    float a[2][NB_TOTAL_FEATURES], entree[2 * DRED_NUM_FEATURES], latent[DRED_LATENT_DIM];
    for (int j = 0; j < 2; j++) {
      lpcnet_compute_single_frame_features_float(analyse, son + p * PAIRE + j * TRAME, a[j], 0);
      memcpy(entree + j * DRED_NUM_FEATURES, a[j], DRED_NUM_FEATURES * sizeof(float));
    }
    dred_rdovae_encode_dframe(rdo, &modele, latent, etat, entree, 0);
    // Chaque description couvre 40 ms : une sur deux suffit.
    if (p & 1) memcpy(latents + p / 2 * DRED_LATENT_DIM, latent, sizeof(latent));
  }
  // Trop long pour cette qualité : on allège jusqu'à ce que la voix tienne dans max.
  while ((taille = ecrire(latents, etat, blocs, q, sortie, max)) < 0 && q < 15) q++;
  if (taille > 0 && capacite > 0) {
    const int place = IMIN(max, (taille + surcout + capacite - 1) / capacite * capacite - surcout);
    while (q > 0 && ecrire(latents, etat, blocs, q - 1, sortie, place) > 0) q--;
    taille = ecrire(latents, etat, blocs, q, sortie, max);
  }
fin:
  free(latents);
  free(analyse);
  free(rdo);
  free(son);
  return taille;
}

// ---------------------------------------------------------------- Reconstruction

static void lire(ec_dec *ec, float *x, const opus_uint8 *echelle, const opus_uint8 *r, const opus_uint8 *p0, int dim) {
  for (int i = 0; i < dim; i++) {
    const int v = r[i] == 0 || p0[i] == 255 ? 0 : ec_laplace_decode_p0(ec, p0[i] << 7, r[i] << 7);
    x[i] = v * 256.f / (echelle[i] == 0 ? 1 : echelle[i]);
  }
}

int sewavoix_longueur(const uint8_t *octets, int n) {
  if (n <= ENTETE || octets[0] >> 4 != VERSION) return -1;
  const int blocs = octets[1] << 8 | octets[2];
  return blocs < 1 || blocs > SEWAVOIX_BLOCS_MAX ? -1 : blocs * SEWAVOIX_BLOC;
}

int sewavoix_decoder(const uint8_t *octets, int n, int16_t *pcm) {
  const int longueur = sewavoix_longueur(octets, n), q = longueur < 0 ? 0 : octets[0] & 15;
  if (longueur < 0) return -1;
  const int blocs = longueur / SEWAVOIX_BLOC;
  RDOVAEDec modele;
  RDOVAEDecState *rdo = calloc(1, sizeof(*rdo));
  FARGANState *synthese = calloc(1, sizeof(*synthese));
  float(*f)[DRED_NUM_FEATURES] = malloc(4 * blocs * sizeof(*f));
  uint8_t *copie = malloc(n);  // ec_dec_init attend des octets modifiables
  int rendu = -1;
  if (!rdo || !synthese || !f || !copie || init_rdovaedec(&modele, rdovaedec_arrays) != 0) goto fin;
  memcpy(copie, octets, n);

  ec_dec ec;
  ec_dec_init(&ec, copie + ENTETE, n - ENTETE);
  float etat[DRED_STATE_DIM], latent[DRED_LATENT_DIM + 1], quatre[4 * DRED_NUM_FEATURES];
  int o = q * DRED_STATE_DIM;
  lire(&ec, etat, dred_state_quant_scales_q8 + o, dred_state_r_q8 + o, dred_state_p0_q8 + o, DRED_STATE_DIM);
  dred_rdovae_dec_init_states(rdo, &modele, etat, 0);
  o = q * DRED_LATENT_DIM;
  latent[DRED_LATENT_DIM] = q * .125f - 1;
  for (int b = blocs - 1; b >= 0; b--) {
    lire(&ec, latent, dred_latent_quant_scales_q8 + o, dred_latent_r_q8 + o, dred_latent_p0_q8 + o, DRED_LATENT_DIM);
    dred_rdovae_decode_qframe(rdo, &modele, quatre, latent, 0);
    for (int j = 0; j < 4; j++) memcpy(f[4 * b + j], quatre + (3 - j) * DRED_NUM_FEATURES, sizeof(*f));
  }
  // Des octets abîmés ne doivent jamais faire lire la synthèse hors de sa mémoire.
  for (int t = 0; t < 4 * blocs; t++) {
    for (int i = 0; i < DRED_NUM_FEATURES; i++) if (!(fabsf(f[t][i]) < 20)) f[t][i] = 0;
    f[t][NB_BANDS] = fmaxf(-1.45f, fminf(1.4f, f[t][NB_BANDS]));
  }

  float debut[5 * NB_FEATURES], zeros[FARGAN_CONT_SAMPLES] = {0}, sortie[TRAME];
  for (int i = 0; i < 5; i++) memcpy(debut + i * NB_FEATURES, f[0], NB_FEATURES * sizeof(float));
  fargan_init(synthese);
  fargan_cont(synthese, zeros, debut);
  // La synthèse a une demi-trame de retard.
  const int retard = TRAME / 2;
  for (int t = 0; t <= 4 * blocs; t++) {
    fargan_synthesize(synthese, sortie, f[IMIN(t, 4 * blocs - 1)]);
    for (int i = 0; i < TRAME; i++) {
      const int j = t * TRAME + i - retard;
      if (j >= 0 && j < longueur) pcm[j] = (int16_t)floorf(.5f + fmaxf(-32767, fminf(32767, 32768.f * sortie[i])));
    }
  }
  rendu = longueur;
fin:
  free(copie);
  free(f);
  free(synthese);
  free(rdo);
  return rendu;
}
