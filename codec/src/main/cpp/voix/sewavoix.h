#ifndef SEWAVOIX_H
#define SEWAVOIX_H

#include <stdint.h>

// Son en 16 bits, 16 000 échantillons par seconde, une seule voie.
#define SEWAVOIX_FREQUENCE 16000
#define SEWAVOIX_BLOC 640          // 40 ms
#define SEWAVOIX_BLOCS_MAX 1500    // 60 s
#define SEWAVOIX_TAILLE_MAX 32768

// Rend le nombre d'octets, 0 si aucun son n'est audible, -1 en cas d'erreur.
// q : 0 (la meilleure qualité) à 15 (la plus légère). Avec capacite > 0, la qualité monte tant que le nombre de SMS ne change pas.
// Elle baisse si la voix ne tient pas dans max octets.
int sewavoix_encoder(const int16_t *pcm, int n, int q, int capacite, int surcout, uint8_t *sortie, int max);

// Nombre d'échantillons, ou -1 si les octets ne sont pas une voix.
int sewavoix_longueur(const uint8_t *octets, int n);

// pcm doit contenir sewavoix_longueur() échantillons. Rend ce nombre, ou -1.
int sewavoix_decoder(const uint8_t *octets, int n, int16_t *pcm);

#endif
