// Gloam URL core — C ABI for the Windows shell.
// Developed by Ayush Gupta · © 2026 Ayush Gupta
#ifndef GLOAM_URL_H
#define GLOAM_URL_H

#ifdef __cplusplus
extern "C" {
#endif

// Resolve omnibox text (bang / URL / bare domain / search) to a URL.
// Returns a heap-allocated UTF-8 string; free with gloam_free_string.
char* gloam_resolve_input(const char* input, const char* engine);

// Strip tracking parameters from an HTTP(S) URL.
// Returns a heap-allocated UTF-8 string; free with gloam_free_string.
char* gloam_clean_url(const char* url);

// Release a string returned by gloam_resolve_input / gloam_clean_url.
void gloam_free_string(char* ptr);

#ifdef __cplusplus
}
#endif

#endif // GLOAM_URL_H
