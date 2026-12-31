// Banc d'essai de la voix, hors d'Android.
//   essai mesure voix.wav [dossier]   tailles, vitesse, et le son reconstruit à plusieurs qualités
//   essai convertir voix.wav sortie.wav q
//   essai hasard                      des octets abîmés ne doivent rien casser
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "sewavoix.h"

static double maintenant(void) {
  struct timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return t.tv_sec + t.tv_nsec / 1e9;
}

static int16_t *lire_wav(const char *nom, int *n) {
  FILE *f = fopen(nom, "rb");
  if (!f) { perror(nom); exit(2); }
  fseek(f, 0, SEEK_END);
  const long t = ftell(f);
  rewind(f);
  uint8_t *o = malloc(t);
  if (fread(o, 1, t, f) != (size_t)t) exit(2);
  fclose(f);
  if (t < 44 || o[20] != 1 || o[22] != 1 || o[34] != 16) { fprintf(stderr, "%s : il faut un son en 16 bits, une seule voie\n", nom); exit(2); }
  long i = 12;
  while (i + 8 <= t && memcmp(o + i, "data", 4)) i += 8 + (o[i + 4] | o[i + 5] << 8 | o[i + 6] << 16 | (long)o[i + 7] << 24);
  i += 8;
  *n = (int)((t - i) / 2);
  int16_t *s = malloc(*n * 2 + 2);
  memcpy(s, o + i, *n * 2);
  free(o);
  return s;
}

static void ecrire_wav(const char *nom, const int16_t *s, int n) {
  FILE *f = fopen(nom, "wb");
  if (!f) { perror(nom); exit(2); }
  const uint32_t d = n * 2, r = d + 36, seize = 16, fe = SEWAVOIX_FREQUENCE, db = 2 * SEWAVOIX_FREQUENCE;
  const uint16_t un = 1, deux = 2, bits = 16;
  fwrite("RIFF", 1, 4, f); fwrite(&r, 4, 1, f); fwrite("WAVEfmt ", 1, 8, f); fwrite(&seize, 4, 1, f);
  fwrite(&un, 2, 1, f); fwrite(&un, 2, 1, f); fwrite(&fe, 4, 1, f); fwrite(&db, 4, 1, f); fwrite(&deux, 2, 1, f); fwrite(&bits, 2, 1, f);
  fwrite("data", 1, 4, f); fwrite(&d, 4, 1, f); fwrite(s, 2, n, f);
  fclose(f);
}

static uint8_t octets[SEWAVOIX_TAILLE_MAX];

static int16_t *aller_retour(const int16_t *s, int n, int q, int *taille, int *longueur) {
  *taille = sewavoix_encoder(s, n, q, 0, 0, octets, sizeof octets);
  if (*taille <= 0) { fprintf(stderr, "Compression impossible : %d\n", *taille); exit(1); }
  *longueur = sewavoix_longueur(octets, *taille);
  int16_t *r = malloc(*longueur * 2);
  if (sewavoix_decoder(octets, *taille, r) != *longueur) { fprintf(stderr, "Lecture impossible\n"); exit(1); }
  return r;
}

int main(int c, char **v) {
  int n, taille, longueur;
  if (c >= 3 && !strcmp(v[1], "mesure")) {
    int16_t *s = lire_wav(v[2], &n);
    printf("%s : %.1f s\n q   octets  kbit/s  SMS  SMS plein  compression  lecture\n", v[2], n / 16000.);
    int avant = 1 << 30;
    for (int q = 0; q < 16; q++) {
      double t0 = maintenant();
      const int plein = sewavoix_encoder(s, n, q, 128, 19, octets, sizeof octets);
      double t1 = maintenant();
      const int q2 = octets[0] & 15;
      int16_t *r = aller_retour(s, n, q, &taille, &longueur);
      double t2 = maintenant();
      sewavoix_decoder(octets, taille, r);
      double t3 = maintenant();
      const int k = (taille + 19 + 127) / 128, k2 = (plein + 19 + 127) / 128;
      printf("%2d  %6d  %6.2f  %3d  q=%-2d %3d  %8.0f ms  %5.0f ms\n", q, taille, taille * 8. / longueur * 16, k, q2, k2, (t1 - t0) * 1000, (t3 - t2) * 1000);
      if (k != k2) { fprintf(stderr, "Le remplissage a ajouté un SMS\n"); return 1; }
      if (taille > avant) { fprintf(stderr, "Une qualité moindre doit être plus légère\n"); return 1; }
      avant = taille;
      if (c > 3) {
        char nom[500];
        snprintf(nom, sizeof nom, "%s/q%02d.wav", v[3], q);
        ecrire_wav(nom, r, longueur);
      }
      free(r);
    }
    free(s);
    return 0;
  }
  if (c == 5 && !strcmp(v[1], "convertir")) {
    int16_t *s = lire_wav(v[2], &n), *r = aller_retour(s, n, atoi(v[4]), &taille, &longueur);
    ecrire_wav(v[3], r, longueur);
    printf("%d %d\n", taille, longueur);
    free(r);
    free(s);
    return 0;
  }
  if (c == 2 && !strcmp(v[1], "hasard")) {
    int16_t *r = malloc(SEWAVOIX_BLOCS_MAX * SEWAVOIX_BLOC * 2);
    srand(1);
    for (int e = 0; e < 120; e++) {
      const int t = 1 + rand() % 400;
      for (int i = 0; i < t; i++) octets[i] = rand();
      if (e % 4) octets[0] = 1 << 4 | e % 16, octets[1] = 0, octets[2] = rand() % 30;
      sewavoix_decoder(octets, t, r);
    }
    // Silence, son très court, saturation et durée maximale.
    memset(r, 0, SEWAVOIX_BLOCS_MAX * SEWAVOIX_BLOC * 2);
    if (sewavoix_encoder(r, 16000, 6, 128, 19, octets, sizeof octets) != 0) return 1;
    if (sewavoix_encoder(r, 100, 6, 128, 19, octets, sizeof octets) != 0) return 1;
    for (int i = 0; i < SEWAVOIX_BLOCS_MAX * SEWAVOIX_BLOC; i++) r[i] = (i / 60) % 2 ? 32767 : -32768;
    const int serre = sewavoix_encoder(r, SEWAVOIX_BLOCS_MAX * SEWAVOIX_BLOC, 0, 128, 19, octets, 4000);
    if (serre <= 0 || serre > 4000) return 1;
    if (sewavoix_encoder(r, SEWAVOIX_BLOCS_MAX * SEWAVOIX_BLOC, 0, 128, 19, octets, sizeof octets) <= 0) return 1;
    free(r);
    puts("Octets abîmés : aucune erreur");
    return 0;
  }
  fprintf(stderr, "essai mesure|convertir|hasard\n");
  return 2;
}
