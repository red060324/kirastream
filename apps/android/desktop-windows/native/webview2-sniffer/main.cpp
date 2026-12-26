// KiraStream Windows Out-of-Process Edge WebView2 Sniffer Helper
// Compiled with MSVC /MT + WebView2LoaderStatic.lib (zero WebView2Loader.dll / VCRUNTIME140.dll).
//
// Security & lifecycle invariants:
// 1. Private non-inheritable protocol write handle (STD_OUTPUT_HANDLE duplicated with bInheritHandle=FALSE);
//    process STD_OUTPUT_HANDLE and STD_ERROR_HANDLE redirected to NUL before WebView2 creation so
//    msedgewebview2.exe child diagnostics never corrupt JSON-Lines or deadlock on 4 KB pipe buffers.
// 2. Non-inheritable Windows JobObject (JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE, no BREAKAWAY_OK)
//    assigned before WebView2 creation + single background stdin-EOF/hard-timeout watchdog thread,
//    guaranteeing zero orphan msedgewebview2.exe processes on cancel, timeout, or parent JVM crash.
// 3. Real hidden top-level HWND (WS_POPUP without WS_VISIBLE, NEVER HWND_MESSAGE) + 1280x720 bounds,
//    forced mute (ICoreWebView2_8::put_IsMuted(TRUE) + --mute-audio), autoplay blocked, script dialogs
//    disabled, NewWindowRequested/DownloadStarting/PermissionRequested blocked.
// 4. Unified document-start hook script + ICoreWebView2::add_WebMessageReceived + ICoreWebView2_4::add_FrameCreated
//    -> ICoreWebView2Frame2::add_WebMessageReceived (nested <iframe> postMessage capture) + non-blocking
//    AddWebResourceRequestedFilter (network interception + ad-domain blocking) + same-origin Cookie capture.

#include <windows.h>
#include <objbase.h>
#include <ole2.h>
#include <shlwapi.h>
#include <io.h>
#include <fcntl.h>

#include <atomic>
#include <algorithm>
#include <cctype>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <functional>
#include <memory>
#include <string>
#include <thread>
#include <vector>

#include "WebView2.h"

namespace {

constexpr size_t kMaxM3u8Bytes = 2u * 1024u * 1024u; // 2 MB hard cap
constexpr UINT_PTR kTimeoutTimerId = 1001;
constexpr UINT kWmCancelFromStdin = WM_APP + 1;

HANDLE g_protocolOut = INVALID_HANDLE_VALUE;
HANDLE g_jobHandle = nullptr;
HWND g_hostHwnd = nullptr;
std::atomic<bool> g_responseEmitted{false};
std::atomic<bool> g_shuttingDown{false};

// -----------------------------------------------------------------------------
// UTF-8 / UTF-16 & Minimal Safe JSON Helpers
// -----------------------------------------------------------------------------

std::wstring utf8ToWide(const std::string& input) {
    if (input.empty()) return L"";
    int needed = MultiByteToWideChar(CP_UTF8, 0, input.data(), static_cast<int>(input.size()), nullptr, 0);
    if (needed <= 0) return L"";
    std::wstring out(static_cast<size_t>(needed), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, input.data(), static_cast<int>(input.size()), out.data(), needed);
    return out;
}

std::string wideToUtf8(const wchar_t* input) {
    if (!input || !*input) return "";
    int len = static_cast<int>(wcslen(input));
    int needed = WideCharToMultiByte(CP_UTF8, 0, input, len, nullptr, 0, nullptr, nullptr);
    if (needed <= 0) return "";
    std::string out(static_cast<size_t>(needed), '\0');
    WideCharToMultiByte(CP_UTF8, 0, input, len, out.data(), needed, nullptr, nullptr);
    return out;
}

std::string toLowerAscii(std::string s) {
    std::transform(s.begin(), s.end(), s.begin(), [](unsigned char c) {
        return static_cast<char>(std::tolower(c));
    });
    return s;
}

std::string stripCrlf(std::string s) {
    size_t pos = s.find_first_of("\r\n");
    if (pos != std::string::npos) {
        s.resize(pos);
    }
    return s;
}

bool startsWithIgnoreCase(const std::string& value, const char* prefix) {
    size_t n = std::strlen(prefix);
    if (value.size() < n) return false;
    for (size_t i = 0; i < n; ++i) {
        if (std::tolower(static_cast<unsigned char>(value[i])) !=
            std::tolower(static_cast<unsigned char>(prefix[i]))) {
            return false;
        }
    }
    return true;
}

bool isHttpOrHttps(const std::string& url) {
    return startsWithIgnoreCase(url, "http://") || startsWithIgnoreCase(url, "https://");
}

bool isAllowedNavigationUrl(const std::string& url) {
    return isHttpOrHttps(url) ||
        startsWithIgnoreCase(url, "about:blank") ||
        startsWithIgnoreCase(url, "blob:");
}

std::string jsonEscape(const std::string& s) {
    std::string out;
    out.reserve(s.size() + 16);
    for (unsigned char c : s) {
        switch (c) {
            case '\"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned int>(c));
                    out += buf;
                } else {
                    out.push_back(static_cast<char>(c));
                }
        }
    }
    return out;
}

bool extractJsonString(const std::string& json, const std::string& key, std::string& out) {
    std::string pattern = "\"" + key + "\"";
    size_t pos = json.find(pattern);
    if (pos == std::string::npos) return false;
    pos = json.find(':', pos + pattern.size());
    if (pos == std::string::npos) return false;
    ++pos;
    while (pos < json.size() && std::isspace(static_cast<unsigned char>(json[pos]))) ++pos;
    if (pos >= json.size() || json[pos] != '\"') return false;
    ++pos;
    std::string result;
    while (pos < json.size()) {
        char c = json[pos++];
        if (c == '\"') {
            out = std::move(result);
            return true;
        }
        if (c == '\\' && pos < json.size()) {
            char esc = json[pos++];
            switch (esc) {
                case '\"': result.push_back('\"'); break;
                case '\\': result.push_back('\\'); break;
                case '/': result.push_back('/'); break;
                case 'b': result.push_back('\b'); break;
                case 'f': result.push_back('\f'); break;
                case 'n': result.push_back('\n'); break;
                case 'r': result.push_back('\r'); break;
                case 't': result.push_back('\t'); break;
                case 'u':
                    if (pos + 4 <= json.size()) {
                        unsigned int code = 0;
                        if (std::sscanf(json.substr(pos, 4).c_str(), "%x", &code) == 1 && code < 0x80) {
                            result.push_back(static_cast<char>(code));
                        }
                        pos += 4;
                    }
                    break;
                default: result.push_back(esc); break;
            }
        } else {
            result.push_back(c);
        }
    }
    return false;
}

bool extractJsonBool(const std::string& json, const std::string& key, bool defaultValue) {
    std::string pattern = "\"" + key + "\"";
    size_t pos = json.find(pattern);
    if (pos == std::string::npos) return defaultValue;
    pos = json.find(':', pos + pattern.size());
    if (pos == std::string::npos) return defaultValue;
    ++pos;
    while (pos < json.size() && std::isspace(static_cast<unsigned char>(json[pos]))) ++pos;
    if (json.compare(pos, 4, "true") == 0) return true;
    if (json.compare(pos, 5, "false") == 0) return false;
    return defaultValue;
}

long long extractJsonInt64(const std::string& json, const std::string& key, long long defaultValue) {
    std::string pattern = "\"" + key + "\"";
    size_t pos = json.find(pattern);
    if (pos == std::string::npos) return defaultValue;
    pos = json.find(':', pos + pattern.size());
    if (pos == std::string::npos) return defaultValue;
    ++pos;
    while (pos < json.size() && std::isspace(static_cast<unsigned char>(json[pos]))) ++pos;
    char* endPtr = nullptr;
    long long val = std::strtoll(json.c_str() + pos, &endPtr, 10);
    if (endPtr == json.c_str() + pos) return defaultValue;
    return val;
}

void writeProtocolLine(const std::string& jsonLine) {
    if (g_protocolOut == INVALID_HANDLE_VALUE) return;
    std::string line = jsonLine;
    line.push_back('\n');
    const char* ptr = line.data();
    DWORD remaining = static_cast<DWORD>(line.size());
    while (remaining > 0) {
        DWORD written = 0;
        if (!WriteFile(g_protocolOut, ptr, remaining, &written, nullptr) || written == 0) {
            break;
        }
        ptr += written;
        remaining -= written;
    }
    FlushFileBuffers(g_protocolOut);
}

// -----------------------------------------------------------------------------
// Protocol Handle Isolation & Non-Inheritable Job Object
// -----------------------------------------------------------------------------

bool isolateProtocolOutputAndRedirectStdToNul() {
    HANDLE origOut = GetStdHandle(STD_OUTPUT_HANDLE);
    if (origOut == INVALID_HANDLE_VALUE || origOut == nullptr) {
        return false;
    }
    // Duplicate with bInheritHandle = FALSE so msedgewebview2.exe CANNOT inherit or corrupt protocol output
    if (!DuplicateHandle(
            GetCurrentProcess(),
            origOut,
            GetCurrentProcess(),
            &g_protocolOut,
            0,
            FALSE,
            DUPLICATE_SAME_ACCESS)) {
        return false;
    }

    SECURITY_ATTRIBUTES sa{};
    sa.nLength = sizeof(sa);
    sa.bInheritHandle = TRUE;
    HANDLE hNul = CreateFileW(
        L"NUL",
        GENERIC_WRITE,
        FILE_SHARE_READ | FILE_SHARE_WRITE,
        &sa,
        OPEN_EXISTING,
        FILE_ATTRIBUTE_NORMAL,
        nullptr);
    if (hNul != INVALID_HANDLE_VALUE) {
        int nulFd = _open_osfhandle(reinterpret_cast<intptr_t>(hNul), _O_WRONLY);
        if (nulFd >= 0) {
            _dup2(nulFd, 1);
            _dup2(nulFd, 2);
            _close(nulFd);
            SetStdHandle(STD_OUTPUT_HANDLE, reinterpret_cast<HANDLE>(_get_osfhandle(1)));
            SetStdHandle(STD_ERROR_HANDLE, reinterpret_cast<HANDLE>(_get_osfhandle(2)));
        } else {
            SetStdHandle(STD_OUTPUT_HANDLE, hNul);
            SetStdHandle(STD_ERROR_HANDLE, hNul);
        }
    }
    return true;
}

void attachNonInheritableKillOnCloseJobObject() {
    // Default SECURITY_ATTRIBUTES = nullptr => bInheritHandle = FALSE (critical so children don't keep job alive)
    HANDLE job = CreateJobObjectW(nullptr, nullptr);
    if (!job) return;
    JOBOBJECT_EXTENDED_LIMIT_INFORMATION info{};
    info.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
    if (SetInformationJobObject(job, JobObjectExtendedLimitInformation, &info, sizeof(info))) {
        if (AssignProcessToJobObject(job, GetCurrentProcess())) {
            g_jobHandle = job;
            return;
        }
    }
    CloseHandle(job);
}

// -----------------------------------------------------------------------------
// Minimal COM Helpers (Zero WRL/WIL Dependency; uses __uuidof to avoid LNK2001)
// -----------------------------------------------------------------------------

// Concrete callback adapters matching WebView2 IDL Invoke signatures
class EnvCompletedHandler final : public ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler {
public:
    template <typename Fn>
    explicit EnvCompletedHandler(Fn fn) : fn_(std::move(fn)) {}
    ULONG STDMETHODCALLTYPE AddRef() override { return static_cast<ULONG>(++ref_); }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG r = static_cast<ULONG>(--ref_);
        if (r == 0) delete this;
        return r;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler)) {
            *ppv = static_cast<ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    HRESULT STDMETHODCALLTYPE Invoke(HRESULT result, ICoreWebView2Environment* env) override {
        return fn_(result, env);
    }
private:
    std::atomic<long> ref_{1};
    std::function<HRESULT(HRESULT, ICoreWebView2Environment*)> fn_;
};

class ControllerCompletedHandler final : public ICoreWebView2CreateCoreWebView2ControllerCompletedHandler {
public:
    explicit ControllerCompletedHandler(std::function<HRESULT(HRESULT, ICoreWebView2Controller*)> fn) : fn_(std::move(fn)) {}
    ULONG STDMETHODCALLTYPE AddRef() override { return static_cast<ULONG>(++ref_); }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG r = static_cast<ULONG>(--ref_);
        if (r == 0) delete this;
        return r;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(ICoreWebView2CreateCoreWebView2ControllerCompletedHandler)) {
            *ppv = static_cast<ICoreWebView2CreateCoreWebView2ControllerCompletedHandler*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    HRESULT STDMETHODCALLTYPE Invoke(HRESULT result, ICoreWebView2Controller* controller) override {
        return fn_(result, controller);
    }
private:
    std::atomic<long> ref_{1};
    std::function<HRESULT(HRESULT, ICoreWebView2Controller*)> fn_;
};

class WebMessageHandler final : public ICoreWebView2WebMessageReceivedEventHandler {
public:
    explicit WebMessageHandler(std::function<HRESULT(ICoreWebView2*, ICoreWebView2WebMessageReceivedEventArgs*)> fn) : fn_(std::move(fn)) {}
    ULONG STDMETHODCALLTYPE AddRef() override { return static_cast<ULONG>(++ref_); }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG r = static_cast<ULONG>(--ref_);
        if (r == 0) delete this;
        return r;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(ICoreWebView2WebMessageReceivedEventHandler)) {
            *ppv = static_cast<ICoreWebView2WebMessageReceivedEventHandler*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    HRESULT STDMETHODCALLTYPE Invoke(ICoreWebView2* sender, ICoreWebView2WebMessageReceivedEventArgs* args) override {
        return fn_(sender, args);
    }
private:
    std::atomic<long> ref_{1};
    std::function<HRESULT(ICoreWebView2*, ICoreWebView2WebMessageReceivedEventArgs*)> fn_;
};

class FrameMessageHandler final : public ICoreWebView2FrameWebMessageReceivedEventHandler {
public:
    explicit FrameMessageHandler(std::function<HRESULT(ICoreWebView2Frame*, ICoreWebView2WebMessageReceivedEventArgs*)> fn) : fn_(std::move(fn)) {}
    ULONG STDMETHODCALLTYPE AddRef() override { return static_cast<ULONG>(++ref_); }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG r = static_cast<ULONG>(--ref_);
        if (r == 0) delete this;
        return r;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(ICoreWebView2FrameWebMessageReceivedEventHandler)) {
            *ppv = static_cast<ICoreWebView2FrameWebMessageReceivedEventHandler*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    HRESULT STDMETHODCALLTYPE Invoke(ICoreWebView2Frame* sender, ICoreWebView2WebMessageReceivedEventArgs* args) override {
        return fn_(sender, args);
    }
private:
    std::atomic<long> ref_{1};
    std::function<HRESULT(ICoreWebView2Frame*, ICoreWebView2WebMessageReceivedEventArgs*)> fn_;
};

class FrameCreatedHandler final : public ICoreWebView2FrameCreatedEventHandler {
public:
    explicit FrameCreatedHandler(std::function<HRESULT(ICoreWebView2*, ICoreWebView2FrameCreatedEventArgs*)> fn) : fn_(std::move(fn)) {}
    ULONG STDMETHODCALLTYPE AddRef() override { return static_cast<ULONG>(++ref_); }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG r = static_cast<ULONG>(--ref_);
        if (r == 0) delete this;
        return r;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(ICoreWebView2FrameCreatedEventHandler)) {
            *ppv = static_cast<ICoreWebView2FrameCreatedEventHandler*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    HRESULT STDMETHODCALLTYPE Invoke(ICoreWebView2* sender, ICoreWebView2FrameCreatedEventArgs* args) override {
        return fn_(sender, args);
    }
private:
    std::atomic<long> ref_{1};
    std::function<HRESULT(ICoreWebView2*, ICoreWebView2FrameCreatedEventArgs*)> fn_;
};

class WebResourceHandler final : public ICoreWebView2WebResourceRequestedEventHandler {
public:
    explicit WebResourceHandler(std::function<HRESULT(ICoreWebView2*, ICoreWebView2WebResourceRequestedEventArgs*)> fn) : fn_(std::move(fn)) {}
    ULONG STDMETHODCALLTYPE AddRef() override { return static_cast<ULONG>(++ref_); }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG r = static_cast<ULONG>(--ref_);
        if (r == 0) delete this;
        return r;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(ICoreWebView2WebResourceRequestedEventHandler)) {
            *ppv = static_cast<ICoreWebView2WebResourceRequestedEventHandler*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    HRESULT STDMETHODCALLTYPE Invoke(ICoreWebView2* sender, ICoreWebView2WebResourceRequestedEventArgs* args) override {
        return fn_(sender, args);
    }
private:
    std::atomic<long> ref_{1};
    std::function<HRESULT(ICoreWebView2*, ICoreWebView2WebResourceRequestedEventArgs*)> fn_;
};

class NavigationStartingHandler final : public ICoreWebView2NavigationStartingEventHandler {
public:
    explicit NavigationStartingHandler(std::function<HRESULT(ICoreWebView2*, ICoreWebView2NavigationStartingEventArgs*)> fn) : fn_(std::move(fn)) {}
    ULONG STDMETHODCALLTYPE AddRef() override { return static_cast<ULONG>(++ref_); }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG r = static_cast<ULONG>(--ref_);
        if (r == 0) delete this;
        return r;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(ICoreWebView2NavigationStartingEventHandler)) {
            *ppv = static_cast<ICoreWebView2NavigationStartingEventHandler*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    HRESULT STDMETHODCALLTYPE Invoke(ICoreWebView2* sender, ICoreWebView2NavigationStartingEventArgs* args) override {
        return fn_(sender, args);
    }
private:
    std::atomic<long> ref_{1};
    std::function<HRESULT(ICoreWebView2*, ICoreWebView2NavigationStartingEventArgs*)> fn_;
};

class NewWindowHandler final : public ICoreWebView2NewWindowRequestedEventHandler {
public:
    ULONG STDMETHODCALLTYPE AddRef() override { return static_cast<ULONG>(++ref_); }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG r = static_cast<ULONG>(--ref_);
        if (r == 0) delete this;
        return r;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(ICoreWebView2NewWindowRequestedEventHandler)) {
            *ppv = static_cast<ICoreWebView2NewWindowRequestedEventHandler*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    HRESULT STDMETHODCALLTYPE Invoke(ICoreWebView2*, ICoreWebView2NewWindowRequestedEventArgs* args) override {
        if (args) args->put_Handled(TRUE);
        return S_OK;
    }
private:
    std::atomic<long> ref_{1};
};

class DownloadStartingHandler final : public ICoreWebView2DownloadStartingEventHandler {
public:
    ULONG STDMETHODCALLTYPE AddRef() override { return static_cast<ULONG>(++ref_); }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG r = static_cast<ULONG>(--ref_);
        if (r == 0) delete this;
        return r;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(ICoreWebView2DownloadStartingEventHandler)) {
            *ppv = static_cast<ICoreWebView2DownloadStartingEventHandler*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    HRESULT STDMETHODCALLTYPE Invoke(ICoreWebView2*, ICoreWebView2DownloadStartingEventArgs* args) override {
        if (args) {
            args->put_Cancel(TRUE);
            args->put_Handled(TRUE);
        }
        return S_OK;
    }
private:
    std::atomic<long> ref_{1};
};

class PermissionRequestedHandler final : public ICoreWebView2PermissionRequestedEventHandler {
public:
    ULONG STDMETHODCALLTYPE AddRef() override { return static_cast<ULONG>(++ref_); }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG r = static_cast<ULONG>(--ref_);
        if (r == 0) delete this;
        return r;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(ICoreWebView2PermissionRequestedEventHandler)) {
            *ppv = static_cast<ICoreWebView2PermissionRequestedEventHandler*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    HRESULT STDMETHODCALLTYPE Invoke(ICoreWebView2*, ICoreWebView2PermissionRequestedEventArgs* args) override {
        if (args) args->put_State(COREWEBVIEW2_PERMISSION_STATE_DENY);
        return S_OK;
    }
private:
    std::atomic<long> ref_{1};
};

class GetCookiesHandler final : public ICoreWebView2GetCookiesCompletedHandler {
public:
    explicit GetCookiesHandler(std::function<HRESULT(HRESULT, ICoreWebView2CookieList*)> fn) : fn_(std::move(fn)) {}
    ULONG STDMETHODCALLTYPE AddRef() override { return static_cast<ULONG>(++ref_); }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG r = static_cast<ULONG>(--ref_);
        if (r == 0) delete this;
        return r;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(ICoreWebView2GetCookiesCompletedHandler)) {
            *ppv = static_cast<ICoreWebView2GetCookiesCompletedHandler*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    HRESULT STDMETHODCALLTYPE Invoke(HRESULT result, ICoreWebView2CookieList* cookieList) override {
        return fn_(result, cookieList);
    }
private:
    std::atomic<long> ref_{1};
    std::function<HRESULT(HRESULT, ICoreWebView2CookieList*)> fn_;
};

class EnvironmentOptionsImpl final : public ICoreWebView2EnvironmentOptions {
public:
    EnvironmentOptionsImpl(std::wstring browserArgs, std::wstring targetVersion)
        : browserArgs_(std::move(browserArgs)), targetVersion_(std::move(targetVersion)) {}

    ULONG STDMETHODCALLTYPE AddRef() override { return static_cast<ULONG>(++ref_); }
    ULONG STDMETHODCALLTYPE Release() override {
        ULONG r = static_cast<ULONG>(--ref_);
        if (r == 0) delete this;
        return r;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == __uuidof(ICoreWebView2EnvironmentOptions)) {
            *ppv = static_cast<ICoreWebView2EnvironmentOptions*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }

    static HRESULT copyWideString(const std::wstring& src, LPWSTR* value) {
        if (!value) return E_POINTER;
        size_t bytes = (src.size() + 1) * sizeof(wchar_t);
        *value = static_cast<LPWSTR>(CoTaskMemAlloc(bytes));
        if (!*value) return E_OUTOFMEMORY;
        std::memcpy(*value, src.c_str(), bytes);
        return S_OK;
    }

    HRESULT STDMETHODCALLTYPE get_AdditionalBrowserArguments(LPWSTR* value) override {
        return copyWideString(browserArgs_, value);
    }
    HRESULT STDMETHODCALLTYPE put_AdditionalBrowserArguments(LPCWSTR value) override {
        browserArgs_ = value ? value : L"";
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE get_Language(LPWSTR* value) override {
        return copyWideString(language_, value);
    }
    HRESULT STDMETHODCALLTYPE put_Language(LPCWSTR value) override {
        language_ = value ? value : L"";
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE get_TargetCompatibleBrowserVersion(LPWSTR* value) override {
        return copyWideString(targetVersion_, value);
    }
    HRESULT STDMETHODCALLTYPE put_TargetCompatibleBrowserVersion(LPCWSTR value) override {
        targetVersion_ = value ? value : L"131.0.2903.40";
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE get_AllowSingleSignOnUsingOSPrimaryAccount(BOOL* allow) override {
        if (!allow) return E_POINTER;
        *allow = FALSE;
        return S_OK;
    }
    HRESULT STDMETHODCALLTYPE put_AllowSingleSignOnUsingOSPrimaryAccount(BOOL) override { return S_OK; }

private:
    std::atomic<long> ref_{1};
    std::wstring browserArgs_;
    std::wstring language_;
    std::wstring targetVersion_;
};

// -----------------------------------------------------------------------------
// Sniffing Session State & Unified Hook Script
// -----------------------------------------------------------------------------

struct SniffRequest {
    std::string sessionId;
    std::string episodePageUrl;
    std::string referer;
    std::string userAgent;
    std::string userDataDir;
    bool adBlockerEnabled = true;
    bool useLegacyParser = false;
    long long timeoutMs = 15000;
};

struct SniffSession {
    SniffRequest req;
    ICoreWebView2Environment* env = nullptr;
    ICoreWebView2Controller* controller = nullptr;
    ICoreWebView2* webview = nullptr;
    std::vector<ICoreWebView2Frame*> childFrames;
    bool resolvingCookie = false;

    void cleanupCom() {
        for (auto* f : childFrames) {
            if (f) f->Release();
        }
        childFrames.clear();
        if (controller) {
            controller->Close();
            controller->Release();
            controller = nullptr;
        }
        if (webview) {
            webview->Release();
            webview = nullptr;
        }
        if (env) {
            env->Release();
            env = nullptr;
        }
    }
};

bool isAdUrl(const std::string& rawUrl) {
    std::string lower = toLowerAscii(rawUrl);
    static const char* kAdNeedles[] = {
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.",
        "hm.baidu.com",
        "pos.baidu.com",
        "cpro.baidu.com",
        "cnzz.com",
        "umeng.com",
        "51.la",
        "adnxs.com",
        "taboola.com",
        "outbrain.com",
    };
    for (const char* needle : kAdNeedles) {
        if (lower.find(needle) != std::string::npos) return true;
    }
    return false;
}

bool isDirectMediaUrl(const std::string& rawUrl) {
    if (!isHttpOrHttps(rawUrl)) return false;
    std::string lower = toLowerAscii(rawUrl);
    size_t q = lower.find_first_of("?#");
    std::string path = (q == std::string::npos) ? lower : lower.substr(0, q);
    auto endsWith = [&](const char* suffix) {
        size_t slen = std::strlen(suffix);
        return path.size() >= slen && path.compare(path.size() - slen, slen, suffix) == 0;
    };
    return endsWith(".m3u8") || endsWith(".mp4") || endsWith(".mkv") || endsWith(".webm") ||
        lower.find(".m3u8?") != std::string::npos || lower.find(".mp4?") != std::string::npos;
}

// Unified Kazumi hook script aligned with Android WebViewStreamSniffer.KAZUMI_UNIFIED_HOOK_SCRIPT
const wchar_t* kUnifiedHookScript = LR"JS(
(function() {
  if (window.__KIRA_WV2_HOOKED__) return;
  window.__KIRA_WV2_HOOKED__ = true;
  const MAX_M3U8 = 2 * 1024 * 1024;
  function emit(payload) {
    try {
      if (window.chrome && window.chrome.webview && window.chrome.webview.postMessage) {
        window.chrome.webview.postMessage(JSON.stringify(payload));
      }
    } catch (_) {}
  }
  function looksMedia(u) {
    if (!u || typeof u !== 'string') return false;
    const low = u.toLowerCase();
    return low.indexOf('.m3u8') !== -1 || low.indexOf('.mp4') !== -1 ||
           low.indexOf('.mkv') !== -1 || low.indexOf('.webm') !== -1;
  }
  function reportUrl(u, method) {
    if (!u || typeof u !== 'string') return;
    const trimmed = u.trim();
    if (!/^https?:\/\//i.test(trimmed)) return;
    if (!looksMedia(trimmed)) return;
    emit({
      kind: 'media',
      streamUrl: trimmed,
      method: method || 'GET',
      m3u8Body: '',
      isHls: trimmed.toLowerCase().indexOf('.m3u8') !== -1
    });
  }
  function reportM3u8Body(u, method, body) {
    if (!body || typeof body !== 'string') return;
    if (body.indexOf('#EXTM3U') === -1) return;
    if (body.length > MAX_M3U8) return;
    emit({
      kind: 'media',
      streamUrl: (typeof u === 'string' && u.length > 0) ? u : window.location.href,
      method: method || 'POST',
      m3u8Body: body,
      isHls: true
    });
  }

  // Bridge compatibility shim for scripts calling window.KiraSniff
  window.KiraSniff = {
    onStreamFound: function(u) { reportUrl(u, 'GET'); },
    onM3u8Body: function(u, m, b) { reportM3u8Body(u, m, b); }
  };

  // 1. Hook window.fetch for #EXTM3U / direct stream URLs
  const origFetch = window.fetch;
  if (typeof origFetch === 'function') {
    window.fetch = function(input, init) {
      const url = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
      const method = (init && init.method) ? String(init.method).toUpperCase() : 'GET';
      reportUrl(url, method);
      return origFetch.apply(this, arguments).then(function(resp) {
        try {
          const ct = (resp.headers && resp.headers.get('content-type')) ? resp.headers.get('content-type').toLowerCase() : '';
          if (ct.indexOf('mpegurl') !== -1 || (url && url.toLowerCase().indexOf('.m3u8') !== -1) || method === 'POST') {
            resp.clone().text().then(function(txt) {
              if (txt && txt.indexOf('#EXTM3U') !== -1) {
                reportM3u8Body(resp.url || url, method, txt);
              }
            }).catch(function(){});
          }
        } catch (_) {}
        return resp;
      });
    };
  }

  // 2. Hook XMLHttpRequest
  const origOpen = XMLHttpRequest.prototype.open;
  const origSend = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function(method, url) {
    this.__kiraMethod = method ? String(method).toUpperCase() : 'GET';
    this.__kiraUrl = url ? String(url) : '';
    return origOpen.apply(this, arguments);
  };
  XMLHttpRequest.prototype.send = function() {
    reportUrl(this.__kiraUrl, this.__kiraMethod);
    this.addEventListener('load', function() {
      try {
        if (this.responseType === '' || this.responseType === 'text') {
          const txt = this.responseText || '';
          if (txt.indexOf('#EXTM3U') !== -1) {
            reportM3u8Body(this.responseURL || this.__kiraUrl, this.__kiraMethod, txt);
          }
        }
      } catch (_) {}
    });
    return origSend.apply(this, arguments);
  };

  // 3. Hook URL.createObjectURL for Blob #EXTM3U playlists
  const origCreateObjUrl = URL.createObjectURL;
  if (typeof origCreateObjUrl === 'function') {
    URL.createObjectURL = function(obj) {
      const blobUrl = origCreateObjUrl.apply(this, arguments);
      try {
        if (obj && typeof obj.text === 'function' && (!obj.size || obj.size <= MAX_M3U8)) {
          obj.text().then(function(txt) {
            if (txt && txt.indexOf('#EXTM3U') !== -1) {
              reportM3u8Body(blobUrl, 'BLOB', txt);
            }
          }).catch(function(){});
        }
      } catch (_) {}
      return blobUrl;
    };
  }

  // 4. Observe dynamically created <video>/<source> elements
  function scanMediaNodes() {
    try {
      const nodes = document.querySelectorAll('video, source');
      for (let i = 0; i < nodes.length; i++) {
        const src = nodes[i].currentSrc || nodes[i].src || nodes[i].getAttribute('src');
        if (src) reportUrl(src, 'GET');
      }
    } catch (_) {}
  }
  const mo = new MutationObserver(scanMediaNodes);
  document.addEventListener('DOMContentLoaded', function() {
    scanMediaNodes();
    if (document.documentElement) {
      mo.observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] });
    }
  });
  setInterval(scanMediaNodes, 400);
})();
)JS";

void emitFinalAndQuit(
    SniffSession* session,
    const std::string& status,
    const std::string& streamUrl = "",
    const std::string& method = "GET",
    const std::string& m3u8Body = "",
    bool isHls = false,
    const std::string& cookieHeader = "",
    const std::string& cookieTargetUrl = "",
    const std::string& errorSummary = "") {
    bool expected = false;
    if (!g_responseEmitted.compare_exchange_strong(expected, true)) {
        return;
    }
    std::string sid = session ? session->req.sessionId : "";
    std::string json = "{";
    json += "\"sessionId\":\"" + jsonEscape(sid) + "\",";
    json += "\"status\":\"" + jsonEscape(status) + "\",";
    json += "\"streamUrl\":\"" + jsonEscape(streamUrl) + "\",";
    json += "\"method\":\"" + jsonEscape(method) + "\",";
    json += "\"m3u8Body\":\"" + jsonEscape(m3u8Body) + "\",";
    json += "\"isHls\":" + std::string(isHls ? "true" : "false") + ",";
    json += "\"cookieHeader\":\"" + jsonEscape(cookieHeader) + "\",";
    json += "\"cookieTargetUrl\":\"" + jsonEscape(cookieTargetUrl) + "\",";
    json += "\"errorSummary\":\"" + jsonEscape(errorSummary) + "\"";
    json += "}";
    writeProtocolLine(json);
    g_shuttingDown.store(true);
    if (session) {
        session->cleanupCom();
    }
    PostQuitMessage(0);
}

void completeWithMediaCandidate(
    SniffSession* session,
    const std::string& streamUrl,
    const std::string& method,
    const std::string& m3u8Body,
    bool isHls) {
    if (!session || g_responseEmitted.load() || session->resolvingCookie) return;

    // Enforce URI & body safety constraints on helper side too
    bool validHttp = isHttpOrHttps(streamUrl);
    bool validBlobM3u8 = startsWithIgnoreCase(streamUrl, "blob:") &&
        !m3u8Body.empty() &&
        m3u8Body.size() <= kMaxM3u8Bytes &&
        m3u8Body.find("#EXTM3U") != std::string::npos;
    if (!validHttp && !validBlobM3u8) {
        return;
    }
    if (m3u8Body.size() > kMaxM3u8Bytes) {
        return;
    }

    session->resolvingCookie = true;
    // Per REV-31: for blob: or non-HTTP URLs, fall back cookieTargetUrl to episodePageUrl
    std::string cookieTarget = validHttp ? streamUrl : session->req.episodePageUrl;

    ICoreWebView2_2* webview2 = nullptr;
    ICoreWebView2CookieManager* cookieMgr = nullptr;
    if (session->webview &&
        SUCCEEDED(session->webview->QueryInterface(__uuidof(ICoreWebView2_2), reinterpret_cast<void**>(&webview2))) &&
        webview2 != nullptr) {
        if (SUCCEEDED(webview2->get_CookieManager(&cookieMgr)) && cookieMgr != nullptr) {
            std::wstring targetW = utf8ToWide(cookieTarget);
            auto* handler = new GetCookiesHandler(
                [session, streamUrl, method, m3u8Body, isHls, cookieTarget](HRESULT hr, ICoreWebView2CookieList* list) -> HRESULT {
                    std::string cookieHeader;
                    if (SUCCEEDED(hr) && list != nullptr) {
                        UINT count = 0;
                        if (SUCCEEDED(list->get_Count(&count))) {
                            for (UINT i = 0; i < count; ++i) {
                                ICoreWebView2Cookie* cookie = nullptr;
                                if (SUCCEEDED(list->GetValueAtIndex(i, &cookie)) && cookie != nullptr) {
                                    LPWSTR nameW = nullptr;
                                    LPWSTR valW = nullptr;
                                    cookie->get_Name(&nameW);
                                    cookie->get_Value(&valW);
                                    std::string name = stripCrlf(wideToUtf8(nameW));
                                    std::string val = stripCrlf(wideToUtf8(valW));
                                    if (nameW) CoTaskMemFree(nameW);
                                    if (valW) CoTaskMemFree(valW);
                                    cookie->Release();
                                    if (!name.empty()) {
                                        if (!cookieHeader.empty()) cookieHeader += "; ";
                                        cookieHeader += name + "=" + val;
                                    }
                                }
                            }
                        }
                    }
                    emitFinalAndQuit(
                        session,
                        "found",
                        streamUrl,
                        method,
                        m3u8Body,
                        isHls,
                        cookieHeader,
                        cookieTarget,
                        "");
                    return S_OK;
                });
            HRESULT hr = cookieMgr->GetCookies(targetW.c_str(), handler);
            handler->Release();
            cookieMgr->Release();
            webview2->Release();
            if (SUCCEEDED(hr)) {
                return;
            }
        } else {
            webview2->Release();
        }
    }

    emitFinalAndQuit(session, "found", streamUrl, method, m3u8Body, isHls, "", cookieTarget, "");
}

void handleWebMessageJson(SniffSession* session, const std::string& rawMsg) {
    if (!session || g_responseEmitted.load() || session->resolvingCookie) return;
    std::string kind;
    if (!extractJsonString(rawMsg, "kind", kind) || kind != "media") return;
    std::string streamUrl;
    std::string method = "GET";
    std::string m3u8Body;
    extractJsonString(rawMsg, "streamUrl", streamUrl);
    extractJsonString(rawMsg, "method", method);
    extractJsonString(rawMsg, "m3u8Body", m3u8Body);
    bool isHls = extractJsonBool(rawMsg, "isHls", false);
    completeWithMediaCandidate(session, streamUrl, method, m3u8Body, isHls);
}

LRESULT CALLBACK hostWndProc(HWND hwnd, UINT msg, WPARAM wParam, LPARAM lParam) {
    auto* session = reinterpret_cast<SniffSession*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
    switch (msg) {
        case WM_TIMER:
            if (wParam == kTimeoutTimerId) {
                KillTimer(hwnd, kTimeoutTimerId);
                emitFinalAndQuit(session, "timeout", "", "GET", "", false, "", "", "WebView2 sniffing timed out");
                return 0;
            }
            break;
        case kWmCancelFromStdin:
            emitFinalAndQuit(session, "error", "", "GET", "", false, "", "", "Cancelled by parent stdin close");
            return 0;
        case WM_DESTROY:
            PostQuitMessage(0);
            return 0;
        default:
            break;
    }
    return DefWindowProcW(hwnd, msg, wParam, lParam);
}

std::string readSingleLineFromStdin(HANDLE hStdin) {
    std::string line;
    char ch = 0;
    DWORD read = 0;
    while (ReadFile(hStdin, &ch, 1, &read, nullptr) && read == 1) {
        if (ch == '\n') break;
        if (ch != '\r') line.push_back(ch);
        if (line.size() > 256 * 1024) break;
    }
    return line;
}

int runCheckRuntime() {
    LPWSTR ver = nullptr;
    HRESULT hr = GetAvailableCoreWebView2BrowserVersionString(nullptr, &ver);
    if (SUCCEEDED(hr) && ver != nullptr && *ver != L'\0') {
        std::string verUtf8 = wideToUtf8(ver);
        CoTaskMemFree(ver);
        writeProtocolLine("{\"status\":\"ok\",\"version\":\"" + jsonEscape(verUtf8) + "\"}");
        return 0;
    }
    if (ver) CoTaskMemFree(ver);
    writeProtocolLine("{\"status\":\"runtime_missing\",\"version\":\"\"}");
    return 0;
}

int runSniffMode() {
    attachNonInheritableKillOnCloseJobObject();

    HANDLE hStdin = GetStdHandle(STD_INPUT_HANDLE);
    std::string reqLine = readSingleLineFromStdin(hStdin);
    if (reqLine.empty()) {
        writeProtocolLine("{\"sessionId\":\"\",\"status\":\"error\",\"errorSummary\":\"Empty stdin request\"}");
        return 1;
    }

    auto session = std::make_unique<SniffSession>();
    extractJsonString(reqLine, "sessionId", session->req.sessionId);
    extractJsonString(reqLine, "episodePageUrl", session->req.episodePageUrl);
    extractJsonString(reqLine, "referer", session->req.referer);
    extractJsonString(reqLine, "userAgent", session->req.userAgent);
    extractJsonString(reqLine, "userDataDir", session->req.userDataDir);
    session->req.adBlockerEnabled = extractJsonBool(reqLine, "adBlockerEnabled", true);
    session->req.useLegacyParser = extractJsonBool(reqLine, "useLegacyParser", false);
    session->req.timeoutMs = std::clamp(extractJsonInt64(reqLine, "timeoutMs", 15000), 1000LL, 120000LL);

    session->req.referer = stripCrlf(session->req.referer);
    session->req.userAgent = stripCrlf(session->req.userAgent);

    if (!isHttpOrHttps(session->req.episodePageUrl)) {
        emitFinalAndQuit(session.get(), "error", "", "GET", "", false, "", "", "Only http:// and https:// URLs are allowed");
        return 0;
    }

    // Check Evergreen WebView2 Runtime availability before COM / window init
    LPWSTR ver = nullptr;
    HRESULT verHr = GetAvailableCoreWebView2BrowserVersionString(nullptr, &ver);
    std::wstring installedVerW;
    if (SUCCEEDED(verHr) && ver != nullptr && *ver != L'\0') {
        installedVerW = ver;
    }
    if (ver) CoTaskMemFree(ver);
    if (installedVerW.empty()) {
        emitFinalAndQuit(
            session.get(),
            "runtime_missing",
            "",
            "GET",
            "",
            false,
            "",
            "",
            "Microsoft Edge WebView2 Evergreen Runtime is not installed");
        return 0;
    }

    HRESULT comHr = OleInitialize(nullptr);
    if (FAILED(comHr)) {
        emitFinalAndQuit(session.get(), "error", "", "GET", "", false, "", "", "OleInitialize failed");
        return 1;
    }

    // Create a REAL hidden top-level Win32 window (WS_OVERLAPPEDWINDOW without WS_VISIBLE;
    // NEVER HWND_MESSAGE, and avoid WS_EX_NOACTIVATE / WS_EX_LAYERED which can trigger
    // ERROR_INVALID_WINDOW_HANDLE (0x80070578) inside CreateCoreWebView2Controller).
    WNDCLASSEXW wc{};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = hostWndProc;
    wc.hInstance = GetModuleHandleW(nullptr);
    wc.lpszClassName = L"KiraWebView2SnifferHost";
    RegisterClassExW(&wc);

    g_hostHwnd = CreateWindowExW(
        0,
        wc.lpszClassName,
        L"KiraStreamSniffer",
        WS_OVERLAPPEDWINDOW, // NOT WS_VISIBLE => hidden, zero taskbar flash
        0, 0, 1280, 720,
        nullptr,  // Top-level, NOT HWND_MESSAGE
        nullptr,
        wc.hInstance,
        nullptr);
    if (!g_hostHwnd) {
        OleUninitialize();
        emitFinalAndQuit(session.get(), "error", "", "GET", "", false, "", "", "CreateWindowExW failed");
        return 1;
    }
    SetWindowLongPtrW(g_hostHwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(session.get()));
    SetTimer(g_hostHwnd, kTimeoutTimerId, static_cast<UINT>(session->req.timeoutMs), nullptr);

    // Single background watchdog thread on the SAME hStdin handle:
    // detects parent cancel / crash (EOF or broken pipe) and hard timeout ceiling.
    const long long hardCeilingMs = session->req.timeoutMs + 3000LL;
    std::thread stdinWatchdog([hStdin]() {
        char buf[64];
        DWORD n = 0;
        while (!g_shuttingDown.load()) {
            BOOL ok = ReadFile(hStdin, buf, sizeof(buf), &n, nullptr);
            if (!ok || n == 0) {
                if (!g_shuttingDown.load()) {
                    if (g_hostHwnd) PostMessageW(g_hostHwnd, kWmCancelFromStdin, 0, 0);
                    Sleep(250);
                    ExitProcess(1);
                }
                break;
            }
        }
    });
    stdinWatchdog.detach();

    std::thread hardTimeoutGuard([hardCeilingMs]() {
        Sleep(static_cast<DWORD>(hardCeilingMs));
        if (!g_shuttingDown.load()) {
            ExitProcess(2);
        }
    });
    hardTimeoutGuard.detach();

    std::wstring userDataW = utf8ToWide(session->req.userDataDir);
    // Use WebView2's official environment variable + nullptr options so WebView2LoaderStatic.lib
    // constructs its native full ICoreWebView2EnvironmentOptions1..8 implementation.
    SetEnvironmentVariableW(
        L"WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS",
        L"--autoplay-policy=document-user-gesture-required "
        L"--mute-audio "
        L"--disable-background-timer-throttling "
        L"--disable-renderer-backgrounding "
        L"--disable-backgrounding-occluded-windows "
        L"--disable-gpu");

    auto formatHr = [](const char* label, HRESULT hr) -> std::string {
        char buf[128];
        std::snprintf(buf, sizeof(buf), "%s (hr=0x%08lx)", label, static_cast<unsigned long>(hr));
        return std::string(buf);
    };

    SniffSession* rawSession = session.get();
    auto* envHandler = new EnvCompletedHandler([rawSession, formatHr](HRESULT hr, ICoreWebView2Environment* env) -> HRESULT {
        if (FAILED(hr) || !env) {
            emitFinalAndQuit(rawSession, "error", "", "GET", "", false, "", "", formatHr("CreateCoreWebView2Environment failed", hr));
            return S_OK;
        }
        rawSession->env = env;
        env->AddRef();

        auto wireController = [rawSession](ICoreWebView2Controller* controller) {
            rawSession->controller = controller;
            controller->AddRef();

            controller->put_IsVisible(FALSE);
            ShowWindow(g_hostHwnd, SW_HIDE);
            RECT bounds{0, 0, 1280, 720};
            controller->put_Bounds(bounds);

            ICoreWebView2* wv = nullptr;
            if (FAILED(controller->get_CoreWebView2(&wv)) || !wv) {
                emitFinalAndQuit(rawSession, "error", "", "GET", "", false, "", "", "get_CoreWebView2 failed");
                return;
            }
            rawSession->webview = wv;

            // Force audio mute via ICoreWebView2_8::put_IsMuted(TRUE)
            ICoreWebView2_8* wv8 = nullptr;
            if (SUCCEEDED(wv->QueryInterface(__uuidof(ICoreWebView2_8), reinterpret_cast<void**>(&wv8))) && wv8) {
                wv8->put_IsMuted(TRUE);
                wv8->Release();
            }

            // Configure hardened headless settings
            ICoreWebView2Settings* settings = nullptr;
            if (SUCCEEDED(wv->get_Settings(&settings)) && settings) {
                settings->put_IsScriptEnabled(TRUE);
                settings->put_IsWebMessageEnabled(TRUE);
                settings->put_AreDefaultScriptDialogsEnabled(FALSE);
                settings->put_IsStatusBarEnabled(FALSE);
                settings->put_AreDevToolsEnabled(FALSE);
                settings->put_AreDefaultContextMenusEnabled(FALSE);
                if (!rawSession->req.userAgent.empty()) {
                    ICoreWebView2Settings2* settings2 = nullptr;
                    if (SUCCEEDED(settings->QueryInterface(__uuidof(ICoreWebView2Settings2), reinterpret_cast<void**>(&settings2))) && settings2) {
                        std::wstring uaW = utf8ToWide(rawSession->req.userAgent);
                        settings2->put_UserAgent(uaW.c_str());
                        settings2->Release();
                    }
                }
                settings->Release();
            }

            EventRegistrationToken tok{};

            // Block popups, downloads, and permission prompts
            auto* newWinHandler = new NewWindowHandler();
            wv->add_NewWindowRequested(newWinHandler, &tok);
            newWinHandler->Release();

            auto* permHandler = new PermissionRequestedHandler();
            wv->add_PermissionRequested(permHandler, &tok);
            permHandler->Release();

            // Navigation allowlist: http(s): / about:blank / blob: only
            auto* navHandler = new NavigationStartingHandler([](ICoreWebView2*, ICoreWebView2NavigationStartingEventArgs* args) -> HRESULT {
                if (!args) return S_OK;
                LPWSTR uriW = nullptr;
                if (SUCCEEDED(args->get_Uri(&uriW)) && uriW) {
                    std::string uri = wideToUtf8(uriW);
                    CoTaskMemFree(uriW);
                    if (!isAllowedNavigationUrl(uri)) {
                        args->put_Cancel(TRUE);
                    }
                }
                return S_OK;
            });
            wv->add_NavigationStarting(navHandler, &tok);
            navHandler->Release();

            // Main-frame JS postMessage handler
            auto* msgHandler = new WebMessageHandler([rawSession](ICoreWebView2*, ICoreWebView2WebMessageReceivedEventArgs* args) -> HRESULT {
                if (!args) return S_OK;
                LPWSTR msgW = nullptr;
                if (SUCCEEDED(args->TryGetWebMessageAsString(&msgW)) && msgW) {
                    std::string msg = wideToUtf8(msgW);
                    CoTaskMemFree(msgW);
                    handleWebMessageJson(rawSession, msg);
                }
                return S_OK;
            });
            wv->add_WebMessageReceived(msgHandler, &tok);
            msgHandler->Release();

            // Child <iframe> support via ICoreWebView2_4::add_FrameCreated -> ICoreWebView2Frame2::add_WebMessageReceived
            // Plus DownloadStarting blocking via ICoreWebView2_4::add_DownloadStarting
            ICoreWebView2_4* wv4 = nullptr;
            if (SUCCEEDED(wv->QueryInterface(__uuidof(ICoreWebView2_4), reinterpret_cast<void**>(&wv4))) && wv4) {
                auto* dlHandler = new DownloadStartingHandler();
                wv4->add_DownloadStarting(dlHandler, &tok);
                dlHandler->Release();

                auto* frameCreatedHandler = new FrameCreatedHandler([rawSession](ICoreWebView2*, ICoreWebView2FrameCreatedEventArgs* args) -> HRESULT {
                    if (!args) return S_OK;
                    ICoreWebView2Frame* frame = nullptr;
                    if (SUCCEEDED(args->get_Frame(&frame)) && frame) {
                        rawSession->childFrames.push_back(frame); // Keep ref until cleanup
                        ICoreWebView2Frame2* frame2 = nullptr;
                        if (SUCCEEDED(frame->QueryInterface(__uuidof(ICoreWebView2Frame2), reinterpret_cast<void**>(&frame2))) && frame2) {
                            EventRegistrationToken fTok{};
                            auto* fMsgHandler = new FrameMessageHandler([rawSession](ICoreWebView2Frame*, ICoreWebView2WebMessageReceivedEventArgs* fArgs) -> HRESULT {
                                if (!fArgs) return S_OK;
                                LPWSTR msgW = nullptr;
                                if (SUCCEEDED(fArgs->TryGetWebMessageAsString(&msgW)) && msgW) {
                                    std::string msg = wideToUtf8(msgW);
                                    CoTaskMemFree(msgW);
                                    handleWebMessageJson(rawSession, msg);
                                }
                                return S_OK;
                            });
                            frame2->add_WebMessageReceived(fMsgHandler, &fTok);
                            fMsgHandler->Release();
                            frame2->Release();
                        }
                    }
                    return S_OK;
                });
                wv4->add_FrameCreated(frameCreatedHandler, &tok);
                frameCreatedHandler->Release();
                wv4->Release();
            }

            // Network-layer interception + ad-domain filtering + Referer injection (fast non-blocking STA callback)
            wv->AddWebResourceRequestedFilter(L"*", COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL);
            auto* resHandler = new WebResourceHandler([rawSession](ICoreWebView2*, ICoreWebView2WebResourceRequestedEventArgs* args) -> HRESULT {
                if (!args) return S_OK;
                ICoreWebView2WebResourceRequest* req = nullptr;
                if (SUCCEEDED(args->get_Request(&req)) && req) {
                    LPWSTR uriW = nullptr;
                    if (SUCCEEDED(req->get_Uri(&uriW)) && uriW) {
                        std::string uri = wideToUtf8(uriW);
                        CoTaskMemFree(uriW);
                        if (!rawSession->req.referer.empty() && uri == rawSession->req.episodePageUrl) {
                            ICoreWebView2HttpRequestHeaders* hdrs = nullptr;
                            if (SUCCEEDED(req->get_Headers(&hdrs)) && hdrs) {
                                std::wstring refW = utf8ToWide(rawSession->req.referer);
                                hdrs->SetHeader(L"Referer", refW.c_str());
                                hdrs->Release();
                            }
                        }
                        if (rawSession->req.adBlockerEnabled && isAdUrl(uri)) {
                            ICoreWebView2WebResourceResponse* blocked = nullptr;
                            if (rawSession->env &&
                                SUCCEEDED(rawSession->env->CreateWebResourceResponse(nullptr, 403, L"Blocked", L"", &blocked)) &&
                                blocked) {
                                args->put_Response(blocked);
                                blocked->Release();
                            }
                        } else if (isDirectMediaUrl(uri)) {
                            std::string lower = toLowerAscii(uri);
                            bool isHls = lower.find(".m3u8") != std::string::npos;
                            completeWithMediaCandidate(rawSession, uri, "GET", "", isHls);
                        }
                    }
                    req->Release();
                }
                return S_OK;
            });
            wv->add_WebResourceRequested(resHandler, &tok);
            resHandler->Release();

            // Inject unified Kazumi hook script on all documents (main + subframes)
            wv->AddScriptToExecuteOnDocumentCreated(kUnifiedHookScript, nullptr);

            // Navigate with custom Referer via NavigateWithWebResourceRequest when Referer is present
            std::wstring targetUrlW = utf8ToWide(rawSession->req.episodePageUrl);
            bool navigatedWithHeaders = false;
            if (!rawSession->req.referer.empty() && rawSession->env) {
                ICoreWebView2Environment2* env2 = nullptr;
                ICoreWebView2_2* wv2 = nullptr;
                if (SUCCEEDED(rawSession->env->QueryInterface(__uuidof(ICoreWebView2Environment2), reinterpret_cast<void**>(&env2))) && env2 &&
                    SUCCEEDED(wv->QueryInterface(__uuidof(ICoreWebView2_2), reinterpret_cast<void**>(&wv2))) && wv2) {
                    std::wstring headersW = L"Referer: " + utf8ToWide(rawSession->req.referer) + L"\r\n";
                    ICoreWebView2WebResourceRequest* navReq = nullptr;
                    if (SUCCEEDED(env2->CreateWebResourceRequest(targetUrlW.c_str(), L"GET", nullptr, headersW.c_str(), &navReq)) && navReq) {
                        if (SUCCEEDED(wv2->NavigateWithWebResourceRequest(navReq))) {
                            navigatedWithHeaders = true;
                        }
                        navReq->Release();
                    }
                }
                if (wv2) wv2->Release();
                if (env2) env2->Release();
            }
            if (!navigatedWithHeaders) {
                wv->Navigate(targetUrlW.c_str());
            }
        };

        auto emitCtrlFailure = [rawSession](HRESULT cHr, const char* phase) {
            DWORD sessId = 0;
            ProcessIdToSessionId(GetCurrentProcessId(), &sessId);
            DWORD activeConsole = WTSGetActiveConsoleSessionId();
            wchar_t winstaBuf[128] = {};
            wchar_t deskBuf[128] = {};
            DWORD needed = 0;
            HWINSTA hwinsta = GetProcessWindowStation();
            if (hwinsta) {
                GetUserObjectInformationW(hwinsta, UOI_NAME, winstaBuf, sizeof(winstaBuf) - sizeof(wchar_t), &needed);
            }
            HDESK hdesk = GetThreadDesktop(GetCurrentThreadId());
            if (hdesk) {
                GetUserObjectInformationW(hdesk, UOI_NAME, deskBuf, sizeof(deskBuf) - sizeof(wchar_t), &needed);
            }
            DWORD winPid = 0;
            DWORD winTid = GetWindowThreadProcessId(g_hostHwnd, &winPid);
            int tidMatch = (winTid == GetCurrentThreadId()) ? 1 : 0;
            char diag[448];
            std::snprintf(
                diag,
                sizeof(diag),
                "CreateCoreWebView2Controller[%s] failed (hr=0x%08lx, isWin=%d, tidMatch=%d, sess=%lu, console=%lu, winsta=%s, desk=%s, job=%d)",
                phase,
                static_cast<unsigned long>(cHr),
                IsWindow(g_hostHwnd) ? 1 : 0,
                tidMatch,
                static_cast<unsigned long>(sessId),
                static_cast<unsigned long>(activeConsole),
                wideToUtf8(winstaBuf).c_str(),
                wideToUtf8(deskBuf).c_str(),
                g_jobHandle ? 1 : 0);
            emitFinalAndQuit(rawSession, "error", "", "GET", "", false, "", "", diag);
        };

        auto* ctrlHandler = new ControllerCompletedHandler([rawSession, wireController, emitCtrlFailure](HRESULT cHr, ICoreWebView2Controller* controller) -> HRESULT {
            if (SUCCEEDED(cHr) && controller) {
                wireController(controller);
                return S_OK;
            }
            if (cHr == HRESULT_FROM_WIN32(ERROR_INVALID_WINDOW_HANDLE) && rawSession->env) {
                // Retry once after mapping the host window via SW_SHOWNOACTIVATE (hidden immediately upon creation)
                ShowWindow(g_hostHwnd, SW_SHOWNOACTIVATE);
                UpdateWindow(g_hostHwnd);
                auto* retryHandler = new ControllerCompletedHandler([wireController, emitCtrlFailure](HRESULT rHr, ICoreWebView2Controller* rCtrl) -> HRESULT {
                    if (SUCCEEDED(rHr) && rCtrl) {
                        wireController(rCtrl);
                    } else {
                        emitCtrlFailure(rHr, "shown-retry");
                    }
                    return S_OK;
                });
                HRESULT hrRetry = rawSession->env->CreateCoreWebView2Controller(g_hostHwnd, retryHandler);
                retryHandler->Release();
                if (FAILED(hrRetry)) {
                    emitCtrlFailure(hrRetry, "shown-retry-call");
                }
                return S_OK;
            }
            emitCtrlFailure(cHr, "initial");
            return S_OK;
        });

        HRESULT hrCtrl = env->CreateCoreWebView2Controller(g_hostHwnd, ctrlHandler);
        ctrlHandler->Release();
        if (FAILED(hrCtrl)) {
            emitFinalAndQuit(rawSession, "error", "", "GET", "", false, "", "", "CreateCoreWebView2Controller call failed");
        }
        return S_OK;
    });

    HRESULT hrEnv = CreateCoreWebView2EnvironmentWithOptions(
        nullptr,
        userDataW.empty() ? nullptr : userDataW.c_str(),
        nullptr,
        envHandler);
    envHandler->Release();

    if (FAILED(hrEnv)) {
        DestroyWindow(g_hostHwnd);
        OleUninitialize();
        emitFinalAndQuit(session.get(), "error", "", "GET", "", false, "", "", formatHr("CreateCoreWebView2EnvironmentWithOptions failed", hrEnv));
        return 1;
    }

    MSG msg{};
    while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }

    g_shuttingDown.store(true);
    session->cleanupCom();
    if (g_hostHwnd) {
        DestroyWindow(g_hostHwnd);
        g_hostHwnd = nullptr;
    }
    OleUninitialize();
    if (g_jobHandle) {
        CloseHandle(g_jobHandle);
        g_jobHandle = nullptr;
    }
    return 0;
}

} // namespace

int main(int argc, char** argv) {
    if (!isolateProtocolOutputAndRedirectStdToNul()) {
        return 1;
    }

    bool checkRuntime = false;
    bool sniffMode = false;
    for (int i = 1; i < argc; ++i) {
        if (std::strcmp(argv[i], "--check-runtime") == 0) {
            checkRuntime = true;
        } else if (std::strcmp(argv[i], "--sniff") == 0) {
            sniffMode = true;
        }
    }

    if (checkRuntime) {
        return runCheckRuntime();
    }
    if (sniffMode) {
        return runSniffMode();
    }

    writeProtocolLine("{\"status\":\"error\",\"errorSummary\":\"Usage: kira-webview2-sniffer --check-runtime | --sniff\"}");
    return 2;
}
