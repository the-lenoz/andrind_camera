#ifndef SC_LOG_H
#define SC_LOG_H

#include "common.h"

#ifndef CAMERA_ONLY
# include <SDL3/SDL_log.h>
#endif

#include "options.h"

#define LOG_STR_IMPL_(x) # x
#define LOG_STR(x) LOG_STR_IMPL_(x)

#ifdef CAMERA_ONLY
#define LOGV(...) sc_log(SC_LOG_LEVEL_VERBOSE, __VA_ARGS__)
#define LOGD(...) sc_log(SC_LOG_LEVEL_DEBUG, __VA_ARGS__)
#define LOGI(...) sc_log(SC_LOG_LEVEL_INFO, __VA_ARGS__)
#define LOGW(...) sc_log(SC_LOG_LEVEL_WARN, __VA_ARGS__)
#define LOGE(...) sc_log(SC_LOG_LEVEL_ERROR, __VA_ARGS__)
#else
#define LOGV(...) SDL_LogVerbose(SDL_LOG_CATEGORY_APPLICATION, __VA_ARGS__)
#define LOGD(...) SDL_LogDebug(SDL_LOG_CATEGORY_APPLICATION, __VA_ARGS__)
#define LOGI(...) SDL_LogInfo(SDL_LOG_CATEGORY_APPLICATION, __VA_ARGS__)
#define LOGW(...) SDL_LogWarn(SDL_LOG_CATEGORY_APPLICATION, __VA_ARGS__)
#define LOGE(...) SDL_LogError(SDL_LOG_CATEGORY_APPLICATION, __VA_ARGS__)

#endif

#define LOG_OOM() \
    LOGE("OOM: %s:%d %s()", __FILE__, __LINE__, __func__)

void
sc_set_log_level(enum sc_log_level level);

enum sc_log_level
sc_get_log_level(void);

void
sc_log(enum sc_log_level level, const char *fmt, ...);
#define LOG(LEVEL, ...) sc_log((LEVEL), __VA_ARGS__)

#ifdef _WIN32
// Log system error (typically returned by GetLastError() or similar)
bool
sc_log_windows_error(const char *prefix, int error);
#endif

void
sc_log_configure(void);

#endif
