cmake_minimum_required(VERSION 3.20)
project(kira_webview2_sniffer LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# Force static CRT (/MT) so kira-webview2-sniffer.exe runs on clean Windows 10/11 machines
# without requiring VC++ Redistributable (VCRUNTIME140.dll / MSVCP140.dll).
set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded")

if(NOT DEFINED WEBVIEW2_SDK_DIR OR WEBVIEW2_SDK_DIR STREQUAL "")
    message(FATAL_ERROR "WEBVIEW2_SDK_DIR must point to extracted Microsoft.Web.WebView2 NuGet directory")
endif()

set(WEBVIEW2_INCLUDE_DIR "${WEBVIEW2_SDK_DIR}/build/native/include")
set(WEBVIEW2_STATIC_LIB "${WEBVIEW2_SDK_DIR}/build/native/x64/WebView2LoaderStatic.lib")

if(NOT EXISTS "${WEBVIEW2_INCLUDE_DIR}/WebView2.h")
    message(FATAL_ERROR "WebView2.h not found at ${WEBVIEW2_INCLUDE_DIR}")
endif()
if(NOT EXISTS "${WEBVIEW2_STATIC_LIB}")
    message(FATAL_ERROR "WebView2LoaderStatic.lib not found at ${WEBVIEW2_STATIC_LIB}")
endif()

add_executable(kira-webview2-sniffer main.cpp)

target_compile_definitions(kira-webview2-sniffer PRIVATE
    UNICODE
    _UNICODE
    NOMINMAX
    WIN32_LEAN_AND_MEAN
    _CRT_SECURE_NO_WARNINGS
)

if(MSVC)
    target_compile_options(kira-webview2-sniffer PRIVATE /W4 /EHsc /MT /utf-8)
    target_link_options(kira-webview2-sniffer PRIVATE /SUBSYSTEM:CONSOLE)
endif()

target_include_directories(kira-webview2-sniffer PRIVATE "${WEBVIEW2_INCLUDE_DIR}")

target_link_libraries(kira-webview2-sniffer PRIVATE
    "${WEBVIEW2_STATIC_LIB}"
    version.lib
    shlwapi.lib
    ole32.lib
    user32.lib
    shell32.lib
    advapi32.lib
)
