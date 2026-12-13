// PEANUTS: the EGL attribute lists the Android GL layer hands the system's EGL (vka_glattr.h; vka_gl.c eglBindAPI, eglChooseConfig, eglCreateContext)
#include "../../gfx/vk_android/vka_glattr.h"
#include <stdio.h>

static int checks, fails;
#define CHECK(c, msg) do { checks++; if (!(c)) { fails++; fprintf(stderr, "FAIL: %s\n", msg); } } while (0)

int main(void) {
    CHECK(vkg_api(VKG_OPENGL_API) == VKG_OPENGL_ES_API, "the desktop GL API becomes OpenGL ES");
    CHECK(vkg_api(VKG_OPENGL_ES_API) == VKG_OPENGL_ES_API && vkg_api(0) == 0, "other APIs pass");

    // a config list as a desktop GL game gives it: RGBA8, depth 24, window and pbuffer surfaces, the desktop GL renderable type, conformant to GL and ES 2
    const int32_t cfg[] = {0x3024, 8, 0x3023, 8, 0x3022, 8, 0x3021, 8, 0x3025, 24, 0x3033, 0x5, VKG_RENDERABLE_TYPE, VKG_OPENGL_BIT, VKG_CONFORMANT, VKG_OPENGL_BIT | 0x4, VKG_NONE};
    int32_t out[64];
    int n = vkg_config_attrs(cfg, out, 64);
    CHECK(n == 8 && out[16] == VKG_NONE, "every pair kept, the list ended");
    CHECK(out[12] == VKG_RENDERABLE_TYPE && out[13] == VKG_OPENGL_ES3_BIT, "the renderable type's desktop bit becomes the ES 3 bit");
    CHECK(out[14] == VKG_CONFORMANT && out[15] == (VKG_OPENGL_ES3_BIT | 0x4), "conformance too, its other bits kept");
    CHECK(out[0] == 0x3024 && out[1] == 8 && out[10] == 0x3033 && out[11] == 0x5, "the other attributes as the game gave them");
    CHECK(vkg_config_attrs(NULL, out, 64) == 0 && out[0] == VKG_NONE, "no list: an empty one");
    CHECK(vkg_config_attrs(cfg, out, 5) == 2 && out[4] == VKG_NONE, "a small output keeps whole pairs and its end");

    // the game's context list (client version 3), with the desktop attributes a GL 4 game could add
    const int32_t ctx[] = {0x3098, 3, VKG_CONTEXT_PROFILE_MASK, 0x1, VKG_CONTEXT_FLAGS, VKG_FORWARD_COMPATIBLE_BIT | 0x1, VKG_NONE};
    n = vkg_context_attrs(ctx, out, 64);
    CHECK(n == 2 && out[0] == 0x3098 && out[1] == 3, "the version kept");
    CHECK(out[2] == VKG_CONTEXT_FLAGS && out[3] == 0x1 && out[4] == VKG_NONE, "the profile mask gone, forward compatibility dropped from the flags");

    // desktop OpenGL 4.5 context attrs clamp to ES 3 (minor omitted); ES 3.2 passes unchanged
    const int32_t ctx45[] = {VKG_CONTEXT_MAJOR_VERSION, 4, VKG_CONTEXT_MINOR_VERSION, 5, VKG_CONTEXT_FLAGS, VKG_FORWARD_COMPATIBLE_BIT, VKG_NONE};
    n = vkg_context_attrs(ctx45, out, 64);
    CHECK(n == 2 && out[0] == VKG_CONTEXT_MAJOR_VERSION && out[1] == 3 && out[2] == VKG_CONTEXT_FLAGS && out[3] == 0 && out[4] == VKG_NONE, "desktop GL 4.5 clamps to ES 3");
    const int32_t ctx32[] = {VKG_CONTEXT_MAJOR_VERSION, 3, VKG_CONTEXT_MINOR_VERSION, 2, VKG_NONE};
    n = vkg_context_attrs(ctx32, out, 64);
    CHECK(n == 2 && out[0] == VKG_CONTEXT_MAJOR_VERSION && out[1] == 3 && out[2] == VKG_CONTEXT_MINOR_VERSION && out[3] == 2 && out[4] == VKG_NONE, "ES 3.2 kept");

    // desktop GLSL #version detection
    size_t vs = 0, ve = 0;
    const char *sh450 = "#version 450\nvoid main(){}";
    CHECK(vkg_glsl_desktop_ver(sh450, strlen(sh450), &vs, &ve) && vs == 0 && ve == 12, "desktop #version 450 detected");
    const char *sh150 = "  #version 150 core\n#define X 1\n";
    CHECK(vkg_glsl_desktop_ver(sh150, strlen(sh150), &vs, &ve) && vs == 2 && ve == 19, "desktop #version 150 core detected");
    const char *sh300es = "#version 300 es\nprecision highp float;\n";
    CHECK(!vkg_glsl_desktop_ver(sh300es, strlen(sh300es), &vs, &ve), "ES #version 300 es left untouched");
    const char *sh100 = "precision mediump float;\nvoid main(){}\n";
    CHECK(!vkg_glsl_desktop_ver(sh100, strlen(sh100), &vs, &ve), "ES 1.00 without #version left untouched");

    // desktop GLSL -> ES 3.20 rewrite: float comparisons promoted, int comparisons preserved
    const char *desk = "#version 450\nuniform float invert, mono; uniform int type;\nvoid main(){ if(invert > 0 || mono > 0 && color.a > 0 && type == 0) {} }";
    char buf[512];
    size_t rlen = vkg_glsl_desktop_to_es(desk, strlen(desk), buf, sizeof buf);
    CHECK(rlen > 0 && strstr(buf, "#version 320 es\nprecision highp float;\n") == buf, "desktop header rewritten to ES 3.20");
    CHECK(strstr(buf, "invert > 0.0") && strstr(buf, "mono > 0.0") && strstr(buf, "color.a > 0.0"), "float comparisons promoted to float literals");
    CHECK(strstr(buf, "type == 0)") != NULL, "int comparison preserved");
    CHECK(vkg_glsl_desktop_to_es(sh300es, strlen(sh300es), buf, sizeof buf) == 0, "ES shader returns 0 (untouched)");

    // desktop unsized internalformat -> ES 3 sized internalformat
    CHECK(vkg_tex_ifmt(0x1903, 0x1401) == 0x8229, "GL_RED + GL_UNSIGNED_BYTE -> GL_R8");
    CHECK(vkg_tex_ifmt(0x8227, 0x1401) == 0x822B, "GL_RG + GL_UNSIGNED_BYTE -> GL_RG8");
    CHECK(vkg_tex_ifmt(0x1908, 0x1401) == 0x1908, "GL_RGBA passes untouched");

    // PEANUTS begin: the GL names with more than two stack-passed arguments: the ones with a wrapper (vka_gl.c WIDE) are no longer refused, the rest still are
    const char *wrapped[] = {"glTexSubImage3D", "glTexSubImage3DOES", "glCompressedTexSubImage3D", "glCompressedTexSubImage3DOES", "glCopyImageSubData", "glCopyImageSubDataEXT", "glCopyImageSubDataOES"};
    const char *refused[] = {"glCopyImageSubDataNV", "glTexSubImage3DNV", "glCompressedTexSubImage3DNV", "glExtGetTexSubImageQCOM", "glClearTexSubImageEXT", "glGetPerfCounterInfoINTEL"};
    int w = 1, r = 1;
    for (size_t i = 0; i < sizeof wrapped / sizeof *wrapped; i++) w &= vkg_wide_is_wrapped(wrapped[i]) && !vkg_wide_is_refused(wrapped[i]);
    for (size_t i = 0; i < sizeof refused / sizeof *refused; i++) r &= vkg_wide_is_refused(refused[i]) && !vkg_wide_is_wrapped(refused[i]);
    CHECK(w && sizeof vkg_wide_wrapped / sizeof *vkg_wide_wrapped == sizeof wrapped / sizeof *wrapped, "the wrapped wide names are served, not refused");
    CHECK(r && sizeof vkg_wide_refused / sizeof *vkg_wide_refused == sizeof refused / sizeof *refused, "the other wide names are still refused");
    CHECK(!vkg_wide_is_wrapped("glTexSubImage2D") && !vkg_wide_is_refused("glTexSubImage2D") && !vkg_wide_is_wrapped("glTexImage3D") && !vkg_wide_is_refused("glTexImage3D"), "names with ten arguments or fewer are neither");
    CHECK(vkg_wide_is_refused("glTexSubImage3DNV") && vkg_wide_is_refused("glCompressedTexSubImage3DNV"), "GL_NV_texture_array's eleven-argument functions are refused");
    // PEANUTS end

    printf("GL layer attributes: %d/%d checks %s\n", checks - fails, checks, fails ? "FAIL" : "ok");
    return fails != 0;
}
