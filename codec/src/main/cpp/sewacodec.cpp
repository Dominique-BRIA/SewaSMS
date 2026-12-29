// Encode une photo en AV1 sous un budget d'octets, en gardant la meilleure
// ressemblance mesurée après agrandissement (section 4.3 du dossier).
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

#include "aom/aom_decoder.h"
#include "aom/aom_encoder.h"
#include "aom/aomcx.h"
#include "aom/aomdx.h"

namespace {

struct Plan {
  int l = 0, h = 0;
  std::vector<float> v;
  Plan() = default;
  Plan(int l_, int h_) : l(l_), h(h_), v(static_cast<size_t>(l_) * h_) {}
};

struct Image {
  Plan y, u, v;  // u et v en demi-résolution
};

float lanczos(float x) {
  x = std::fabs(x);
  if (x < 1e-6f) return 1.f;
  if (x >= 3.f) return 0.f;
  const float p = static_cast<float>(M_PI) * x;
  return 3.f * std::sin(p) * std::sin(p / 3.f) / (p * p);
}

struct Noyau {
  int debut;
  std::vector<float> poids;
};

std::vector<Noyau> noyaux(int de, int vers) {
  const float r = static_cast<float>(de) / vers, e = std::max(r, 1.f), rayon = 3.f * e;
  std::vector<Noyau> n(vers);
  for (int i = 0; i < vers; i++) {
    const float c = (i + 0.5f) * r - 0.5f;
    const int a = static_cast<int>(std::ceil(c - rayon)), b = static_cast<int>(std::floor(c + rayon));
    n[i].debut = a;
    float s = 0;
    for (int j = a; j <= b; j++) {
      const float w = lanczos((j - c) / e);
      n[i].poids.push_back(w);
      s += w;
    }
    for (float &w : n[i].poids) w /= s;
  }
  return n;
}

Plan redimensionner(const Plan &s, int l, int h) {
  if (s.l == l && s.h == h) return s;
  Plan t(l, s.h), d(l, h);
  const auto nx = noyaux(s.l, l), ny = noyaux(s.h, h);
  for (int y = 0; y < s.h; y++) {
    const float *src = &s.v[static_cast<size_t>(y) * s.l];
    for (int x = 0; x < l; x++) {
      float a = 0;
      for (size_t j = 0; j < nx[x].poids.size(); j++)
        a += nx[x].poids[j] * src[std::clamp(nx[x].debut + static_cast<int>(j), 0, s.l - 1)];
      t.v[static_cast<size_t>(y) * l + x] = a;
    }
  }
  for (int y = 0; y < h; y++) {
    float *dst = &d.v[static_cast<size_t>(y) * l];
    for (size_t j = 0; j < ny[y].poids.size(); j++) {
      const float w = ny[y].poids[j];
      const float *src = &t.v[static_cast<size_t>(std::clamp(ny[y].debut + static_cast<int>(j), 0, s.h - 1)) * l];
      for (int x = 0; x < l; x++) dst[x] += w * src[x];
    }
  }
  return d;
}

// Ressemblance moyenne (SSIM) sur des fenêtres de 8 x 8, tous les 4 pixels.
double ssim(const Plan &a, const Plan &b) {
  const double c1 = 6.5025, c2 = 58.5225;
  double total = 0;
  long n = 0;
  for (int y = 0; y + 8 <= a.h; y += 4)
    for (int x = 0; x + 8 <= a.l; x += 4) {
      float sa = 0, sb = 0, saa = 0, sbb = 0, sab = 0;
      for (int j = 0; j < 8; j++) {
        const float *p = &a.v[static_cast<size_t>(y + j) * a.l + x], *q = &b.v[static_cast<size_t>(y + j) * b.l + x];
        for (int i = 0; i < 8; i++) {
          sa += p[i];
          sb += q[i];
          saa += p[i] * p[i];
          sbb += q[i] * q[i];
          sab += p[i] * q[i];
        }
      }
      const double ma = sa / 64, mb = sb / 64;
      const double va = saa / 64 - ma * ma, vb = sbb / 64 - mb * mb, cov = sab / 64 - ma * mb;
      total += (2 * ma * mb + c1) * (2 * cov + c2) / ((ma * ma + mb * mb + c1) * (va + vb + c2));
      n++;
    }
  return n ? total / n : 0;
}

void copier(const Plan &p, uint8_t *d, int pas) {
  for (int y = 0; y < p.h; y++)
    for (int x = 0; x < p.l; x++)
      d[y * pas + x] = static_cast<uint8_t>(std::clamp(p.v[static_cast<size_t>(y) * p.l + x] + 0.5f, 0.f, 255.f));
}

std::vector<uint8_t> encoder(const Image &im, int q, int vitesse) {
  std::vector<uint8_t> sortie;
  aom_codec_iface_t *av1 = aom_codec_av1_cx();
  aom_codec_enc_cfg_t cfg;
  if (aom_codec_enc_config_default(av1, &cfg, AOM_USAGE_GOOD_QUALITY)) return sortie;
  cfg.g_w = im.y.l;
  cfg.g_h = im.y.h;
  cfg.g_limit = 1;
  cfg.g_lag_in_frames = 0;
  cfg.g_threads = 4;
  cfg.kf_mode = AOM_KF_DISABLED;
  cfg.kf_max_dist = 0;
  cfg.rc_end_usage = AOM_Q;
  cfg.rc_min_quantizer = 0;
  cfg.rc_max_quantizer = 63;
  aom_codec_ctx_t ctx;
  if (aom_codec_enc_init(&ctx, av1, &cfg, 0)) return sortie;
  aom_codec_control(&ctx, AOME_SET_CPUUSED, vitesse);
  aom_codec_control(&ctx, AOME_SET_CQ_LEVEL, q);
  aom_codec_control(&ctx, AOME_SET_TUNING, AOM_TUNE_SSIM);
  aom_codec_control(&ctx, AV1E_SET_COLOR_RANGE, AOM_CR_FULL_RANGE);
  aom_codec_control(&ctx, AV1E_SET_ROW_MT, 1);
  aom_image_t img;
  if (aom_img_alloc(&img, AOM_IMG_FMT_I420, im.y.l, im.y.h, 16)) {
    img.range = AOM_CR_FULL_RANGE;
    copier(im.y, img.planes[AOM_PLANE_Y], img.stride[AOM_PLANE_Y]);
    copier(im.u, img.planes[AOM_PLANE_U], img.stride[AOM_PLANE_U]);
    copier(im.v, img.planes[AOM_PLANE_V], img.stride[AOM_PLANE_V]);
    bool ok = !aom_codec_encode(&ctx, &img, 0, 1, AOM_EFLAG_FORCE_KF);
    for (int tour = 0; ok && tour < 2; tour++) {
      aom_codec_iter_t it = nullptr;
      while (const aom_codec_cx_pkt_t *p = aom_codec_get_cx_data(&ctx, &it))
        if (p->kind == AOM_CODEC_CX_FRAME_PKT) {
          const uint8_t *b = static_cast<const uint8_t *>(p->data.frame.buf);
          sortie.insert(sortie.end(), b, b + p->data.frame.sz);
        }
      if (tour == 0) ok = !aom_codec_encode(&ctx, nullptr, 0, 1, 0);
    }
    if (!ok) sortie.clear();
    aom_img_free(&img);
  }
  aom_codec_destroy(&ctx);
  // Le séparateur temporel (2 octets) ne sert à rien pour une image seule.
  if (sortie.size() > 2 && sortie[0] == 0x12 && sortie[1] == 0x00) sortie.erase(sortie.begin(), sortie.begin() + 2);
  return sortie;
}

bool decoder(const uint8_t *octets, size_t n, Image &im) {
  aom_codec_ctx_t ctx;
  aom_codec_dec_cfg_t cfg = {2, 0, 0, 1};
  if (aom_codec_dec_init(&ctx, aom_codec_av1_dx(), &cfg, 0)) return false;
  bool ok = false;
  if (!aom_codec_decode(&ctx, octets, n, nullptr)) {
    aom_codec_iter_t it = nullptr;
    const aom_image_t *i = aom_codec_get_frame(&ctx, &it);
    if (i && i->fmt == AOM_IMG_FMT_I420 && i->d_w >= 2 && i->d_h >= 2 && i->d_w <= 2048 && i->d_h <= 2048) {
      const int l = i->d_w, h = i->d_h;
      auto lire = [&](int plan, int pl, int ph) {
        Plan p(pl, ph);
        for (int y = 0; y < ph; y++)
          for (int x = 0; x < pl; x++) p.v[static_cast<size_t>(y) * pl + x] = i->planes[plan][y * i->stride[plan] + x];
        return p;
      };
      im.y = lire(AOM_PLANE_Y, l, h);
      if (i->monochrome) {
        im.u = im.v = Plan((l + 1) / 2, (h + 1) / 2);
        std::fill(im.u.v.begin(), im.u.v.end(), 128.f);
        std::fill(im.v.v.begin(), im.v.v.end(), 128.f);
      } else {
        im.u = lire(AOM_PLANE_U, (l + 1) / 2, (h + 1) / 2);
        im.v = lire(AOM_PLANE_V, (l + 1) / 2, (h + 1) / 2);
      }
      ok = true;
    }
  }
  aom_codec_destroy(&ctx);
  return ok;
}

int pair(double x) { return std::max(16, static_cast<int>(std::lround(x / 2)) * 2); }

std::vector<uint8_t> meilleure(const Plan &y, const Plan &u, const Plan &v, size_t budget, const std::vector<int> &cotes) {
  struct Essai {
    double note = -1;
    int q = 63;
    Image im;
    std::vector<uint8_t> octets;
  } mieux;
  const int grand = std::max(y.l, y.h);
  int dernier = 0;
  for (int cote : cotes) {
    cote = std::min(cote, grand);
    if (cote == dernier) continue;
    dernier = cote;
    const double f = static_cast<double>(cote) / grand;
    const int l = pair(y.l * f), h = pair(y.h * f);
    Essai e;
    e.im = {redimensionner(y, l, h), redimensionner(u, l / 2, h / 2), redimensionner(v, l / 2, h / 2)};
    // La taille décroît quand q augmente : recherche dichotomique du plus petit q qui tient.
    int bas = 0, haut = 63;
    while (bas <= haut) {
      const int q = (bas + haut) / 2;
      auto o = encoder(e.im, q, 6);
      if (!o.empty() && o.size() <= budget) {
        e.q = q;
        e.octets = std::move(o);
        haut = q - 1;
      } else {
        bas = q + 1;
      }
    }
    Image d;
    if (e.octets.empty() || !decoder(e.octets.data(), e.octets.size(), d)) continue;
    e.note = ssim(y, redimensionner(d.y, y.l, y.h));
    if (e.note > mieux.note) mieux = std::move(e);
  }
  if (mieux.octets.empty()) return {};
  // Dernier passage, plus lent : il gagne quelques octets, donc parfois un cran de qualité.
  for (int q = std::max(0, mieux.q - 2); q <= mieux.q; q++) {
    auto o = encoder(mieux.im, q, 3);
    if (!o.empty() && o.size() <= budget) return o;
  }
  return mieux.octets;
}

}  // namespace

extern "C" JNIEXPORT jbyteArray JNICALL
Java_sewachat_codec_Natif_encoder(JNIEnv *env, jobject, jintArray pixels, jint l, jint h, jint budget, jintArray jcotes) {
  if (l < 16 || h < 16 || env->GetArrayLength(pixels) < l * h) return nullptr;
  std::vector<jint> px(static_cast<size_t>(l) * h);
  env->GetIntArrayRegion(pixels, 0, l * h, px.data());
  std::vector<int> cotes(env->GetArrayLength(jcotes));
  env->GetIntArrayRegion(jcotes, 0, static_cast<jsize>(cotes.size()), reinterpret_cast<jint *>(cotes.data()));
  Plan y(l, h), u(l, h), v(l, h);
  for (size_t i = 0; i < px.size(); i++) {
    const float r = (px[i] >> 16) & 255, g = (px[i] >> 8) & 255, b = px[i] & 255;
    y.v[i] = 0.299f * r + 0.587f * g + 0.114f * b;
    u.v[i] = 128.f + (b - y.v[i]) * 0.564334f;
    v.v[i] = 128.f + (r - y.v[i]) * 0.713267f;
  }
  const auto o = meilleure(y, u, v, budget, cotes);
  if (o.empty()) return nullptr;
  jbyteArray s = env->NewByteArray(static_cast<jsize>(o.size()));
  if (s) env->SetByteArrayRegion(s, 0, static_cast<jsize>(o.size()), reinterpret_cast<const jbyte *>(o.data()));
  return s;
}

// Rend largeur, hauteur, puis les pixels ARGB.
extern "C" JNIEXPORT jintArray JNICALL
Java_sewachat_codec_Natif_decoder(JNIEnv *env, jobject, jbyteArray octets) {
  std::vector<uint8_t> o(env->GetArrayLength(octets));
  env->GetByteArrayRegion(octets, 0, static_cast<jsize>(o.size()), reinterpret_cast<jbyte *>(o.data()));
  Image im;
  if (o.empty() || !decoder(o.data(), o.size(), im)) return nullptr;
  const int l = im.y.l, h = im.y.h;
  const Plan u = redimensionner(im.u, l, h), v = redimensionner(im.v, l, h);
  std::vector<jint> px(2 + static_cast<size_t>(l) * h);
  px[0] = l;
  px[1] = h;
  auto borne = [](float x) { return static_cast<uint32_t>(std::clamp(x + 0.5f, 0.f, 255.f)); };
  for (size_t i = 0; i < im.y.v.size(); i++) {
    const float a = im.y.v[i], cb = u.v[i] - 128.f, cr = v.v[i] - 128.f;
    px[i + 2] = static_cast<jint>(0xFF000000u | borne(a + 1.402f * cr) << 16 | borne(a - 0.344136f * cb - 0.714136f * cr) << 8 | borne(a + 1.772f * cb));
  }
  jintArray s = env->NewIntArray(static_cast<jsize>(px.size()));
  if (s) env->SetIntArrayRegion(s, 0, static_cast<jsize>(px.size()), px.data());
  return s;
}
