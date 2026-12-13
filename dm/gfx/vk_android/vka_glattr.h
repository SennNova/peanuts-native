// PEANUTS: what vka_gl.c changes in a game's EGL calls before the system's EGL gets them (NVIDIA's driver takes the desktop GL API with ES shaders; the system's takes ES).
// Free of EGL's headers so the Mac's unit test (dm/host/tests/t_android_glattr.c) can check it
#ifndef VKA_GLATTR_H
#define VKA_GLATTR_H
#include <stdint.h>
#include <string.h>   // PEANUTS: strcmp (the wide-name tables below)

#define VKG_NONE 0x3038
#define VKG_RENDERABLE_TYPE 0x3040
#define VKG_CONFORMANT 0x3042
#define VKG_OPENGL_BIT 0x0008
#define VKG_OPENGL_ES3_BIT 0x0040
#define VKG_OPENGL_API 0x30A2
#define VKG_OPENGL_ES_API 0x30A0
#define VKG_CONTEXT_MAJOR_VERSION 0x3098
#define VKG_CONTEXT_MINOR_VERSION 0x30FB
#define VKG_CONTEXT_FLAGS 0x30FC
#define VKG_CONTEXT_PROFILE_MASK 0x30FD
#define VKG_FORWARD_COMPATIBLE_BIT 0x0002

static inline uint32_t vkg_api(uint32_t api) { return api == VKG_OPENGL_API ? VKG_OPENGL_ES_API : api; }

// The game's config attributes (NULL: none) into out (cap ints, at least 1), with the renderable type's and conformance's desktop GL bit replaced by the ES 3 bit; the pairs that do
// not fit are left out. Returns the number of pairs written; out ends with VKG_NONE
static inline int vkg_config_attrs(const int32_t *in, int32_t *out, int cap) {
    int k = 0;
    for (int i = 0; in && in[i] != VKG_NONE && k + 2 < cap; i += 2) {
        out[k] = in[i]; out[k + 1] = in[i + 1];
        if ((in[i] == VKG_RENDERABLE_TYPE || in[i] == VKG_CONFORMANT) && (in[i + 1] & VKG_OPENGL_BIT)) out[k + 1] = (in[i + 1] & ~VKG_OPENGL_BIT) | VKG_OPENGL_ES3_BIT;
        k += 2;
    }
    out[k] = VKG_NONE;
    return k / 2;
}
// The game's context attributes without the desktop ones: the profile mask goes, the flags lose forward compatibility, and a desktop GL version above ES 3.2
// (major > 3, or 3.x with minor > 2) clamps to ES 3 (minor omitted so the system gives its highest ES 3.x context); ES versions pass as they are
static inline int vkg_context_attrs(const int32_t *in, int32_t *out, int cap) {
    int maj = 0, min = 0;
    for (int i = 0; in && in[i] != VKG_NONE; i += 2) {
        if (in[i] == VKG_CONTEXT_MAJOR_VERSION) maj = in[i + 1];
        else if (in[i] == VKG_CONTEXT_MINOR_VERSION) min = in[i + 1];
    }
    int clamp = maj > 3 || (maj == 3 && min > 2);
    int k = 0;
    for (int i = 0; in && in[i] != VKG_NONE && k + 2 < cap; i += 2) {
        if (in[i] == VKG_CONTEXT_PROFILE_MASK) continue;
        if (clamp && in[i] == VKG_CONTEXT_MINOR_VERSION) continue;
        out[k] = in[i];
        out[k + 1] = in[i] == VKG_CONTEXT_FLAGS ? in[i + 1] & ~VKG_FORWARD_COMPATIBLE_BIT
                   : (clamp && in[i] == VKG_CONTEXT_MAJOR_VERSION) ? 3 : in[i + 1];
        k += 2;
    }
    out[k] = VKG_NONE;
    return k / 2;
}

// Finds a desktop GLSL #version directive at the start of a shader piece (e.g. "#version 450", "#version 150 core").
// Returns 1 with [vs, ve) spanning the directive line (excluding the newline) when desktop GLSL is found; returns 0 for ES shaders ("es") or pieces without #version
static inline int vkg_glsl_desktop_ver(const char *s, size_t n, size_t *vs, size_t *ve) {
    size_t i = 0;
    while (i < n && (s[i] == ' ' || s[i] == '\t' || s[i] == '\r' || s[i] == '\n')) i++;
    if (i >= n || s[i] != '#') return 0;
    size_t start = i++;
    while (i < n && (s[i] == ' ' || s[i] == '\t')) i++;
    if (i + 7 > n || memcmp(s + i, "version", 7) != 0) return 0;
    i += 7;
    if (i >= n || (s[i] != ' ' && s[i] != '\t')) return 0;
    while (i < n && (s[i] == ' ' || s[i] == '\t')) i++;
    int ver = 0, digits = 0;
    while (i < n && s[i] >= '0' && s[i] <= '9') { ver = ver * 10 + (s[i++] - '0'); digits++; }
    if (!digits || ver < 110) return 0;
    size_t end = i;
    while (end < n && s[end] != '\n' && s[end] != '\r') end++;
    while (i < end && (s[i] == ' ' || s[i] == '\t')) i++;
    if (i + 2 <= end && s[i] == 'e' && s[i + 1] == 's' && (i + 2 == end || s[i + 2] == ' ' || s[i + 2] == '\t')) return 0;
    *vs = start; *ve = end;
    return 1;
}

static inline int vkg_id_ch(char c) { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_'; }

// Whether identifier tok[0..tlen) is declared as a float in src[0..slen) (e.g. "float invert;", "uniform float mono;")
static inline int vkg_glsl_is_float_var(const char *src, size_t slen, const char *tok, size_t tlen) {
    if (!tlen) return 0;
    for (size_t i = 0; i + 5 < slen; i++) {
        if (memcmp(src + i, "float", 5) != 0) continue;
        if (i > 0 && vkg_id_ch(src[i - 1])) continue;
        if (src[i + 5] != ' ' && src[i + 5] != '\t' && src[i + 5] != '\n' && src[i + 5] != '\r') continue;
        size_t j = i + 5;
        while (j < slen && src[j] != ';' && src[j] != ')' && src[j] != '{') {
            while (j < slen && (src[j] == ' ' || src[j] == '\t' || src[j] == '\n' || src[j] == '\r' || src[j] == ',')) j++;
            size_t a = j;
            while (j < slen && vkg_id_ch(src[j])) j++;
            if (j - a == tlen && memcmp(src + a, tok, tlen) == 0) return 1;
            while (j < slen && src[j] != ',' && src[j] != ';' && src[j] != ')' && src[j] != '{') j++;
        }
    }
    return 0;
}

// Rewrites a desktop GLSL shader to OpenGL ES 3.20: replaces the desktop #version line with "#version 320 es" + highp defaults,
// and promotes integer literals in comparisons against float variables or single-channel swizzles (.x/.y/.z/.w/.r/.g/.b/.a) to float literals (".0").
// Returns 0 when the shader is already ES or has no #version line; otherwise returns the rewritten length (excluding NUL). Pass out=NULL to measure
static inline size_t vkg_glsl_desktop_to_es(const char *in, size_t in_len, char *out, size_t out_cap) {
    size_t vs = 0, ve = 0;
    if (!vkg_glsl_desktop_ver(in, in_len, &vs, &ve)) return 0;
    static const char hdr[] = "#version 320 es\nprecision highp float;\nprecision highp int;";
    size_t pos = 0;
    #define VKG_PUT(ch) do { if (out && pos < out_cap) out[pos] = (ch); pos++; } while (0)
    for (size_t i = 0; i < vs; i++) VKG_PUT(in[i]);
    for (size_t i = 0; i < sizeof(hdr) - 1; i++) VKG_PUT(hdr[i]);
    size_t i = ve;
    while (i < in_len) {
        char c = in[i];
        int op_len = 0;
        if ((c == '>' || c == '<') && i + 1 < in_len && in[i + 1] == '=') op_len = 2;
        else if (c == '>' || c == '<') op_len = 1;
        else if ((c == '=' || c == '!') && i + 1 < in_len && in[i + 1] == '=') op_len = 2;
        if (op_len) {
            size_t b = i;
            while (b > ve && (in[b - 1] == ' ' || in[b - 1] == '\t')) b--;
            size_t te = b;
            while (b > ve && vkg_id_ch(in[b - 1])) b--;
            size_t ts = b;
            int lhs_float = 0;
            if (te > ts) {
                if (ts > ve && in[ts - 1] == '.' && te - ts == 1 && strchr("xyzwrgba", in[ts])) lhs_float = 1;
                else if (vkg_glsl_is_float_var(in + ve, in_len - ve, in + ts, te - ts)) lhs_float = 1;
            }
            size_t j = i + (size_t)op_len;
            while (j < in_len && (in[j] == ' ' || in[j] == '\t')) j++;
            size_t ds = j;
            while (j < in_len && in[j] >= '0' && in[j] <= '9') j++;
            size_t de = j;
            int is_int_lit = lhs_float && de > ds && (de == in_len || (in[de] != '.' && in[de] != 'e' && in[de] != 'E' && !vkg_id_ch(in[de])));
            if (is_int_lit) {
                for (size_t k = i; k < de; k++) VKG_PUT(in[k]);
                VKG_PUT('.'); VKG_PUT('0');
                i = de;
                continue;
            }
        }
        VKG_PUT(c);
        i++;
    }
    #undef VKG_PUT
    if (out && out_cap) out[pos < out_cap ? pos : out_cap - 1] = '\0';
    return pos;
}

// Desktop OpenGL allows unsized GL_RED / GL_RG / GL_DEPTH_COMPONENT / GL_DEPTH_STENCIL as glTexImage2D internalformat;
// OpenGL ES 3.0+ rejects those unsized values and requires sized internal formats (GL_R8, GL_RG8, etc.)
static inline int32_t vkg_tex_ifmt(int32_t ifmt, uint32_t ty) {
    if (ifmt == 0x1903) {   // GL_RED
        if (ty == 0x1401) return 0x8229;   // GL_UNSIGNED_BYTE -> GL_R8
        if (ty == 0x140B) return 0x822D;   // GL_HALF_FLOAT -> GL_R16F
        if (ty == 0x1406) return 0x822E;   // GL_FLOAT -> GL_R32F
    } else if (ifmt == 0x8227) {   // GL_RG
        if (ty == 0x1401) return 0x822B;   // GL_UNSIGNED_BYTE -> GL_RG8
        if (ty == 0x140B) return 0x822F;   // GL_HALF_FLOAT -> GL_RG16F
        if (ty == 0x1406) return 0x8230;   // GL_FLOAT -> GL_RG32F
    } else if (ifmt == 0x1902) {   // GL_DEPTH_COMPONENT
        if (ty == 0x1403) return 0x81A5;   // GL_UNSIGNED_SHORT -> GL_DEPTH_COMPONENT16
        if (ty == 0x1405) return 0x81A6;   // GL_UNSIGNED_INT -> GL_DEPTH_COMPONENT24
        if (ty == 0x1406) return 0x8CAC;   // GL_FLOAT -> GL_DEPTH_COMPONENT32F
    } else if (ifmt == 0x84F9) {   // GL_DEPTH_STENCIL
        return 0x88F0;             // GL_DEPTH24_STENCIL8
    }
    return ifmt;
}

// PEANUTS begin: the OpenGL ES 3.2 functions and extensions (the NDK's gl32.h and gl2ext.h) with more than two stack-passed arguments (AAPCS64: integers and pointers in x0-x7,
// floats in s0-s7 apart; glDrawVkImageNV's ninth float is one stack slot and fits). The plain forward stub carries x0-x7 and two stack slots, so these never go through it.
// Wrapped (vka_gl.c WIDE): a wrapper of its own reads the arguments past x7 from the game's stack. The NDK declares each of them with the same parameters as its core function
static const char *const vkg_wide_wrapped[] = {
    "glTexSubImage3D", "glTexSubImage3DOES",                             // 11
    "glCompressedTexSubImage3D", "glCompressedTexSubImage3DOES",         // 11
    "glCopyImageSubData", "glCopyImageSubDataEXT", "glCopyImageSubDataOES",   // 15
};
// Refused: eglGetProcAddress gives a null pointer and a red line (their 11th and later integer arguments would be garbage). glCopyImageSubDataNV and GL_NV_texture_array's
// glTexSubImage3DNV / glCompressedTexSubImage3DNV are not in the NDK's headers (the Khronos registry's prototypes)
static const char *const vkg_wide_refused[] = {
    "glCopyImageSubDataNV",                                              // 15
    "glTexSubImage3DNV", "glCompressedTexSubImage3DNV",                  // 11
    "glExtGetTexSubImageQCOM",                                           // 11
    "glClearTexSubImageEXT",                                             // 11
    "glGetPerfCounterInfoINTEL",                                         // 11
};
static inline int vkg_name_in(const char *const *list, size_t n, const char *name) { for (size_t i = 0; i < n; i++) if (!strcmp(list[i], name)) return 1; return 0; }
static inline int vkg_wide_is_wrapped(const char *name) { return vkg_name_in(vkg_wide_wrapped, sizeof vkg_wide_wrapped / sizeof *vkg_wide_wrapped, name); }
static inline int vkg_wide_is_refused(const char *name) { return vkg_name_in(vkg_wide_refused, sizeof vkg_wide_refused / sizeof *vkg_wide_refused, name); }
// PEANUTS end
#endif
