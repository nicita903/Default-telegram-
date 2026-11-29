#include <jni.h>
#include <android/bitmap.h>
#include <rlottie.h>
#include <vpx/vpx_decoder.h>
#include <vpx/vp8dx.h>
#include <zlib.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>

// This pinned Telegram fork defines this entry point in the global namespace.
void configureModelCacheSize(size_t);

namespace {
constexpr size_t MaxFile = 8 * 1024 * 1024;
constexpr size_t MaxJson = 2 * 1024 * 1024;
struct Element { uint64_t id; size_t header, data, end; bool unknown; };
struct Packet { size_t color = 0, colorSize = 0, alpha = 0, alphaSize = 0; double ms = 0; };
struct Sticker {
    std::unique_ptr<rlottie::Animation> animation;
    std::vector<uint8_t> bytes;
    std::vector<Packet> packets;
    std::vector<uint32_t> raster;
    vpx_codec_ctx_t color{}, alpha{};
    bool colorOpen = false, alphaOpen = false, vp9 = true, hasAlpha = false;
    vpx_image_t *colorFrame = nullptr, *alphaFrame = nullptr;
    int decoded = -1, width = 0, height = 0;
    double fps = 30, duration = 0, timeScale = 1000000, defaultDuration = 33333333;
    uint64_t track = 0;
    ~Sticker() { closeCodecs(); }
    void closeCodecs() {
        if (colorOpen) vpx_codec_destroy(&color);
        if (alphaOpen) vpx_codec_destroy(&alpha);
        colorOpen = alphaOpen = false; colorFrame = alphaFrame = nullptr; decoded = -1;
    }
    void openCodecs() {
        closeCodecs();
        vpx_codec_dec_cfg_t config{}; config.threads = 1;
        auto *codec = vp9 ? vpx_codec_vp9_dx() : vpx_codec_vp8_dx();
        if (vpx_codec_dec_init(&color, codec, &config, 0) != VPX_CODEC_OK) throw std::runtime_error("VPx color init");
        colorOpen = true;
        if (hasAlpha) {
            if (vpx_codec_dec_init(&alpha, codec, &config, 0) != VPX_CODEC_OK) throw std::runtime_error("VPx alpha init");
            alphaOpen = true;
        }
    }
};

uint64_t vint(const std::vector<uint8_t>& b, size_t& p, size_t end, bool id, bool *unknown = nullptr) {
    if (p >= end || b[p] == 0) throw std::runtime_error("EBML vint");
    uint8_t marker = 0x80; int length = 1;
    while (!(b[p] & marker)) { marker >>= 1; ++length; }
    if (length > (id ? 4 : 8) || size_t(length) > end - p) throw std::runtime_error("EBML length");
    uint64_t value = id ? b[p] : b[p] & (marker - 1); ++p;
    for (int i = 1; i < length; ++i) value = (value << 8) | b[p++];
    if (unknown) *unknown = !id && value == ((uint64_t(1) << (7 * length)) - 1);
    return value;
}
Element element(const std::vector<uint8_t>& b, size_t& p, size_t end) {
    Element e{}; e.header = p; e.id = vint(b, p, end, true);
    uint64_t size = vint(b, p, end, false, &e.unknown); e.data = p;
    if (!e.unknown && size > end - p) throw std::runtime_error("EBML bounds");
    e.end = e.unknown ? end : p + size; p = e.end; return e;
}
uint64_t integer(const std::vector<uint8_t>& b, const Element& e) {
    if (e.end - e.data > 8) throw std::runtime_error("EBML integer");
    uint64_t v = 0; for (size_t p = e.data; p < e.end; ++p) v = (v << 8) | b[p]; return v;
}
double number(const std::vector<uint8_t>& b, const Element& e) {
    auto bits = integer(b, e);
    if (e.end - e.data == 4) { auto u = uint32_t(bits); float f; std::memcpy(&f, &u, 4); return f; }
    if (e.end - e.data == 8) { double d; std::memcpy(&d, &bits, 8); return d; }
    throw std::runtime_error("EBML float");
}
void tracks(Sticker& s, const Element& root) {
    auto& b = s.bytes;
    for (size_t p = root.data; p < root.end;) {
        auto entry = element(b, p, root.end); if (entry.id != 0xAE) continue;
        uint64_t track = 0, kind = 0; std::string codec; int w = 0, h = 0; double defaultNs = s.defaultDuration;
        for (size_t q = entry.data; q < entry.end;) {
            auto e = element(b, q, entry.end);
            if (e.id == 0xD7) track = integer(b, e);
            if (e.id == 0x83) kind = integer(b, e);
            if (e.id == 0x86) codec.assign(reinterpret_cast<const char*>(b.data() + e.data), e.end - e.data);
            if (e.id == 0x23E383) defaultNs = integer(b, e);
            if (e.id == 0xE0) for (size_t v = e.data; v < e.end;) {
                auto dim = element(b, v, e.end);
                if (dim.id == 0xB0) w = int(integer(b, dim));
                if (dim.id == 0xBA) h = int(integer(b, dim));
                if (dim.id == 0x53C0 && integer(b, dim) != 0) s.hasAlpha = true;
            }
        }
        if (kind == 1 && (codec == "V_VP9" || codec == "V_VP8")) {
            if (s.track != 0 || track == 0 || w < 1 || h < 1 || w > 512 || h > 512) throw std::runtime_error("Sticker video track");
            s.track = track; s.vp9 = codec == "V_VP9"; s.width = w; s.height = h; s.defaultDuration = defaultNs;
        }
    }
}
void addBlock(Sticker& s, const Element& block, size_t alpha, size_t alphaSize, uint64_t clusterTime) {
    auto& b = s.bytes; size_t p = block.data;
    uint64_t track = vint(b, p, block.end, false);
    if (track != s.track) return;
    if (block.end - p < 3) throw std::runtime_error("Sticker block");
    int16_t time = int16_t((uint16_t(b[p]) << 8) | b[p + 1]);
    uint8_t flags = b[p + 2]; p += 3;
    // Telegram sticker blocks are not laced. Never render an unsupported layout as opaque video.
    if ((flags & 6) != 0 || p >= block.end || s.packets.size() >= 600) throw std::runtime_error("Unsupported sticker block");
    double ms = (double(clusterTime) + time) * s.timeScale / 1000000;
    if (!std::isfinite(ms) || ms < 0 || ms > 10000 || (!s.packets.empty() && ms < s.packets.back().ms)) throw std::runtime_error("Sticker timestamps");
    s.packets.push_back({p, block.end - p, alpha, alphaSize, ms});
    if (alphaSize) s.hasAlpha = true;
}
size_t cluster(Sticker& s, const Element& root) {
    auto& b = s.bytes; uint64_t time = 0;
    for (size_t p = root.data; p < root.end;) {
        auto e = element(b, p, root.end);
        if (e.id == 0x1F43B675 || e.id == 0x1C53BB6B || e.id == 0x1654AE6B) return e.header;
        if (e.id == 0xE7) time = integer(b, e);
        if (e.id == 0xA3) addBlock(s, e, 0, 0, time);
        if (e.id == 0xA0) {
            Element block{}; size_t alpha = 0, alphaSize = 0;
            for (size_t q = e.data; q < e.end;) {
                auto part = element(b, q, e.end);
                if (part.id == 0xA1) block = part;
                if (part.id == 0x75A1) for (size_t r = part.data; r < part.end;) {
                    auto more = element(b, r, part.end); if (more.id != 0xA6) continue;
                    uint64_t addId = 1; Element data{};
                    for (size_t a = more.data; a < more.end;) {
                        auto item = element(b, a, more.end);
                        if (item.id == 0xEE) addId = integer(b, item);
                        if (item.id == 0xA5) data = item;
                    }
                    if (addId == 1 && data.id) { alpha = data.data; alphaSize = data.end - data.data; }
                }
            }
            if (block.id) addBlock(s, block, alpha, alphaSize, time);
        }
    }
    return root.end;
}
void loadWebm(Sticker& s, const std::string& path) {
    std::ifstream file(path, std::ios::binary | std::ios::ate);
    auto size = file.tellg(); if (!file || size <= 0 || size > std::streamoff(MaxFile)) throw std::runtime_error("Sticker size");
    s.bytes.resize(size_t(size)); file.seekg(0); if (!file.read(reinterpret_cast<char*>(s.bytes.data()), size)) throw std::runtime_error("Sticker read");
    auto& b = s.bytes;
    for (size_t p = 0; p < b.size();) {
        auto segment = element(b, p, b.size()); if (segment.id != 0x18538067) continue;
        double durationUnits = 0;
        for (size_t q = segment.data; q < segment.end;) {
            auto e = element(b, q, segment.end);
            if (e.id == 0x1549A966) for (size_t k = e.data; k < e.end;) {
                auto info = element(b, k, e.end);
                if (info.id == 0x2AD7B1) s.timeScale = integer(b, info);
                if (info.id == 0x4489) durationUnits = number(b, info);
            }
            if (e.id == 0x1654AE6B) tracks(s, e);
            if (e.id == 0x1F43B675) q = cluster(s, e);
        }
        s.duration = durationUnits * s.timeScale / 1000000;
    }
    if (!s.track || s.packets.empty()) throw std::runtime_error("No sticker video");
    s.duration = std::max(s.duration, s.packets.back().ms + s.defaultDuration / 1000000);
    if (!std::isfinite(s.duration) || s.duration <= 0 || s.duration > 10000) throw std::runtime_error("Sticker duration");
    // If AlphaMode is advertised, require a real alpha bitstream. Do not silently lose transparency.
    if (s.hasAlpha && std::none_of(s.packets.begin(), s.packets.end(), [](const Packet& p) { return p.alphaSize != 0; })) throw std::runtime_error("Missing alpha");
    s.openCodecs();
}
void loadTgs(Sticker& s, const std::string& path, const std::string& key) {
    gzFile file = gzopen(path.c_str(), "rb"); if (!file) throw std::runtime_error("TGS read");
    std::string json; char chunk[8192]; int count;
    while ((count = gzread(file, chunk, sizeof(chunk))) > 0 && json.size() <= MaxJson) json.append(chunk, size_t(count));
    const bool okay = count == 0 && json.size() <= MaxJson; gzclose(file);
    if (!okay) throw std::runtime_error("TGS decompression");
    static std::once_flag cache; std::call_once(cache, [] { ::configureModelCacheSize(24); });
    s.animation = rlottie::Animation::loadFromData(std::move(json), key);
    if (!s.animation) throw std::runtime_error("TGS parse");
    size_t w = 0, h = 0; s.animation->size(w, h);
    if (!w || !h || w > 1024 || h > 1024 || s.animation->totalFrame() > 1000) throw std::runtime_error("TGS bounds");
    s.width = int(w); s.height = int(h); s.fps = s.animation->frameRate();
    if (!std::isfinite(s.fps) || s.fps <= 0 || s.fps > 120 || !s.animation->totalFrame()) throw std::runtime_error("TGS timing");
    s.duration = s.animation->totalFrame() * 1000.0 / s.fps;
}
uint8_t clamp(int v) { return uint8_t(std::clamp(v, 0, 255)); }
void videoPixels(Sticker& s, uint8_t *out, const AndroidBitmapInfo& info) {
    auto *c = s.colorFrame; auto *a = s.alphaFrame;
    if (!c || c->bit_depth != 8 || c->d_w != unsigned(s.width) || c->d_h != unsigned(s.height) ||
        (s.hasAlpha && (!a || a->bit_depth != 8 || a->d_w != c->d_w || a->d_h != c->d_h))) throw std::runtime_error("VPx frame layout");
    const bool full = c->range == VPX_CR_FULL_RANGE, bt709 = c->cs == VPX_CS_BT_709;
    for (unsigned y = 0; y < info.height; ++y) {
        unsigned sy = uint64_t(y) * c->d_h / info.height; auto *row = out + y * info.stride;
        for (unsigned x = 0; x < info.width; ++x) {
            unsigned sx = uint64_t(x) * c->d_w / info.width;
            int yy = c->planes[0][sy * c->stride[0] + sx];
            int u = c->planes[1][(sy >> c->y_chroma_shift) * c->stride[1] + (sx >> c->x_chroma_shift)] - 128;
            int v = c->planes[2][(sy >> c->y_chroma_shift) * c->stride[2] + (sx >> c->x_chroma_shift)] - 128;
            int luma = full ? yy * 256 : std::max(0, yy - 16) * 298;
            int r = (luma + (full ? (bt709 ? 403 : 359) : (bt709 ? 459 : 409)) * v + 128) >> 8;
            int g = (luma - (full ? (bt709 ? 48 : 88) : (bt709 ? 55 : 100)) * u - (full ? (bt709 ? 120 : 183) : (bt709 ? 136 : 208)) * v + 128) >> 8;
            int blue = (luma + (full ? (bt709 ? 475 : 454) : (bt709 ? 541 : 516)) * u + 128) >> 8;
            unsigned opacity = a ? a->planes[0][sy * a->stride[0] + sx] : 255;
            row[x * 4] = (clamp(r) * opacity + 127) / 255;
            row[x * 4 + 1] = (clamp(g) * opacity + 127) / 255;
            row[x * 4 + 2] = (clamp(blue) * opacity + 127) / 255;
            row[x * 4 + 3] = opacity;
        }
    }
}
double render(Sticker& s, double elapsed, uint8_t *out, const AndroidBitmapInfo& info) {
    double phase = std::fmod(std::max(0.0, elapsed), s.duration);
    if (s.animation) {
        size_t frame = std::min(size_t(phase * s.fps / 1000), s.animation->totalFrame() - 1);
        s.raster.resize(size_t(info.width) * info.height);
        s.animation->renderSync(frame, rlottie::Surface(s.raster.data(), info.width, info.height, info.width * 4), true);
        for (unsigned y = 0; y < info.height; ++y) for (unsigned x = 0; x < info.width; ++x) {
            auto p = s.raster[size_t(y) * info.width + x]; auto *dest = out + y * info.stride + x * 4;
            dest[0] = (p >> 16) & 255; dest[1] = (p >> 8) & 255; dest[2] = p & 255; dest[3] = p >> 24;
        }
        return (frame + 1) * 1000.0 / s.fps - phase;
    }
    auto found = std::upper_bound(s.packets.begin(), s.packets.end(), phase, [](double t, const Packet& p) { return t < p.ms; });
    int target = found == s.packets.begin() ? 0 : int(found - s.packets.begin() - 1);
    if (target < s.decoded) s.openCodecs();
    while (s.decoded < target) {
        const auto& p = s.packets[size_t(++s.decoded)];
        if (vpx_codec_decode(&s.color, s.bytes.data() + p.color, unsigned(p.colorSize), nullptr, 0) != VPX_CODEC_OK) throw std::runtime_error("VPx decode");
        vpx_codec_iter_t it = nullptr; if (auto *frame = vpx_codec_get_frame(&s.color, &it)) s.colorFrame = frame;
        if (p.alphaSize) {
            if (vpx_codec_decode(&s.alpha, s.bytes.data() + p.alpha, unsigned(p.alphaSize), nullptr, 0) != VPX_CODEC_OK) throw std::runtime_error("VPx alpha decode");
            it = nullptr; if (auto *frame = vpx_codec_get_frame(&s.alpha, &it)) s.alphaFrame = frame;
        }
    }
    videoPixels(s, out, info);
    return (target + 1 < int(s.packets.size()) ? s.packets[size_t(target + 1)].ms : s.duration) - phase;
}
}

extern "C" JNIEXPORT jlong JNICALL Java_com_vector_messenger_feature_media_NativeSticker_nativeOpen(JNIEnv *env, jobject, jstring path, jstring key, jboolean tgs) {
    const char *p = env->GetStringUTFChars(path, nullptr); if (!p) return 0;
    std::string local(p); env->ReleaseStringUTFChars(path, p);
    const char *k = env->GetStringUTFChars(key, nullptr); if (!k) return 0;
    std::string cacheKey(k); env->ReleaseStringUTFChars(key, k);
    try { auto s = std::make_unique<Sticker>(); if (tgs) loadTgs(*s, local, cacheKey); else loadWebm(*s, local); return reinterpret_cast<jlong>(s.release()); }
    catch (...) { return 0; }
}
extern "C" JNIEXPORT jdoubleArray JNICALL Java_com_vector_messenger_feature_media_NativeSticker_nativeInfo(JNIEnv *env, jobject, jlong ptr) {
    auto *s = reinterpret_cast<Sticker*>(ptr); if (!s) return nullptr;
    double values[] = {double(s->width), double(s->height), s->duration, s->animation ? s->fps : 0};
    auto array = env->NewDoubleArray(4); if (array) env->SetDoubleArrayRegion(array, 0, 4, values); return array;
}
extern "C" JNIEXPORT jlong JNICALL Java_com_vector_messenger_feature_media_NativeSticker_nativeRender(JNIEnv *env, jobject, jlong ptr, jobject bitmap, jlong elapsed) {
    auto *s = reinterpret_cast<Sticker*>(ptr); AndroidBitmapInfo info{}; void *pixels = nullptr;
    if (!s || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info.width == 0 || info.height == 0 || info.width > 512 || info.height > 512 || AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return -1;
    jlong delay = -1;
    try { delay = std::max<jlong>(1, jlong(std::ceil(render(*s, double(elapsed), static_cast<uint8_t*>(pixels), info)))); } catch (...) { }
    AndroidBitmap_unlockPixels(env, bitmap); return delay;
}
extern "C" JNIEXPORT void JNICALL Java_com_vector_messenger_feature_media_NativeSticker_nativeClose(JNIEnv *, jobject, jlong ptr) { delete reinterpret_cast<Sticker*>(ptr); }
