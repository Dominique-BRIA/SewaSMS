#include <jni.h>

#include <vector>

extern "C" {
#include "sewavoix.h"
}

// Rend un tableau vide si aucun son n'est audible.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_sewachat_codec_Natif_encoderVoix(JNIEnv *env, jobject, jshortArray son, jint n, jint qualite, jint capacite, jint surcout, jint max) {
  if (n <= 0 || n > env->GetArrayLength(son)) return nullptr;
  std::vector<jshort> s(n);
  env->GetShortArrayRegion(son, 0, n, s.data());
  std::vector<uint8_t> o(max > 0 && max < SEWAVOIX_TAILLE_MAX ? max : SEWAVOIX_TAILLE_MAX);
  const int t = sewavoix_encoder(s.data(), n, qualite, capacite, surcout, o.data(), static_cast<int>(o.size()));
  if (t < 0) return nullptr;
  jbyteArray r = env->NewByteArray(t);
  if (r) env->SetByteArrayRegion(r, 0, t, reinterpret_cast<const jbyte *>(o.data()));
  return r;
}

extern "C" JNIEXPORT jshortArray JNICALL
Java_sewachat_codec_Natif_decoderVoix(JNIEnv *env, jobject, jbyteArray octets) {
  std::vector<uint8_t> o(env->GetArrayLength(octets));
  env->GetByteArrayRegion(octets, 0, static_cast<jsize>(o.size()), reinterpret_cast<jbyte *>(o.data()));
  const int t = static_cast<int>(o.size()), n = sewavoix_longueur(o.data(), t);
  if (n <= 0) return nullptr;
  std::vector<jshort> s(n);
  if (sewavoix_decoder(o.data(), t, s.data()) != n) return nullptr;
  jshortArray r = env->NewShortArray(n);
  if (r) env->SetShortArrayRegion(r, 0, n, s.data());
  return r;
}
