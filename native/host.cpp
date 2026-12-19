// SPDX-License-Identifier: GPL-3.0-only
// Adapted 2026-12-15 from errorcode26/cloudstream-desktop-unofficial
// 5892a1ac6acb0469fdd6be64c4a5631090905e18, windows/webview_win32.cpp,
// DesktopMpvEngine.kt and player-ui/player.js. Per-session STA, restricted messages,
// embedded page and CloudStream Desktop JNI replace global bindings and URL loading.
// Modified 2026-12-16: session lifetime, isolated resource serving and input validation.
// Integrated build: maintain sibling stacking and preserve the original frame across fullscreen.
#include <windows.h>
#include <shlwapi.h>
#include <string_view>
#include <wrl/client.h>
#include <WebView2.h>
__CRT_UUID_DECL(ICoreWebView2EnvironmentOptions,0x2fde08a8,0x1e9a,0x4766,0x8c,0x05,0x95,0xa9,0xce,0xb9,0xd1,0xc5)
#include <mpv/client.h>
#include <jni.h>
#include <thread>
#include <atomic>
#include <memory>
#include <cstdio>
#include <cstring>
#include <string>
#include <deque>
#include <mutex>
__CRT_UUID_DECL(ICoreWebView2Controller2,0xc979903e,0xd4ca,0x4228,0x92,0xeb,0x47,0xee,0x3f,0xa9,0x6e,0xab)
__CRT_UUID_DECL(ICoreWebView2CreateCoreWebView2ControllerCompletedHandler,0x6c4819f3,0xc9b7,0x4260,0x81,0x27,0xc9,0xf5,0xbd,0xe7,0xf6,0x8c)
__CRT_UUID_DECL(ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler,0x4e8a3389,0xc9d8,0x4bd2,0xb6,0xb5,0x12,0x4f,0xee,0x6c,0xc1,0x4d)
__CRT_UUID_DECL(ICoreWebView2NavigationStartingEventHandler,0x9adbe429,0xf36d,0x432b,0x9d,0xdc,0xf8,0x88,0x1f,0xbd,0x76,0xe3)
__CRT_UUID_DECL(ICoreWebView2NewWindowRequestedEventHandler,0xd4c185fe,0xc81c,0x4989,0x97,0xaf,0x2d,0x3f,0xa7,0xab,0x56,0x51)
__CRT_UUID_DECL(ICoreWebView2WebMessageReceivedEventHandler,0x57213f19,0x00e6,0x49fa,0x8e,0x07,0x89,0x8e,0xa0,0x1e,0xcb,0xd2)
__CRT_UUID_DECL(ICoreWebView2ProcessFailedEventHandler,0x79e0aea4,0x990b,0x42d9,0xaa,0x1d,0x0f,0xcc,0x2e,0x5b,0xc7,0xf1)
__CRT_UUID_DECL(ICoreWebView2WebResourceRequestedEventHandler,0xab00b74c,0x15f1,0x4646,0x80,0xe8,0xe7,0x63,0x41,0xd2,0x5d,0x71)
using Microsoft::WRL::ComPtr;
namespace {
template<class I,class F> struct Callback:I {
    std::atomic<ULONG> refs{1};
    F fn;
    std::weak_ptr<int> lifetime;
    Callback(F f):fn(f){}
    virtual ~Callback()=default;
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID id,void** out) override {
        if(id!=IID_IUnknown && id!=__uuidof(I)){*out=nullptr;return E_NOINTERFACE;}
        *out=static_cast<I*>(this); AddRef(); return S_OK;
    }
    ULONG STDMETHODCALLTYPE AddRef() override{return ++refs;}
    ULONG STDMETHODCALLTYPE Release() override{auto n=--refs;if(!n)delete this;return n;}
};
template<class I, class F, class A, class B>
struct Handler final:Callback<I,F>{
    using Callback<I,F>::Callback;
    HRESULT STDMETHODCALLTYPE Invoke(A a,B b) override{
        // WebView2 callbacks and invalidation are serialized on the owning STA.
        if(this->lifetime.expired()) return S_OK;
        try { return this->fn(a,b); } catch (...) { return E_FAIL; }
    }
};
template<class I,class F,class A,class B>
ComPtr<I> callback(std::shared_ptr<int> lifetime,F fn,HRESULT (STDMETHODCALLTYPE I::*)(A,B)=&I::Invoke){
    ComPtr<I> p;
    auto* h=new Handler<I,F,A,B>(fn); h->lifetime=lifetime; p.Attach(h);
    return p;
}
#define handler(T,fn) callback<T>(lifetime,fn,&T::Invoke)
// Scope networking restrictions to this WebView2 environment. Do not modify
// process-wide browser options used by other CloudStream components.
struct LocalOptions final : ICoreWebView2EnvironmentOptions {
    std::atomic<ULONG> refs{1};
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID id,void** out) override {
        if(!out)return E_POINTER;
        *out=nullptr;
        if(id!=IID_IUnknown && id!=__uuidof(ICoreWebView2EnvironmentOptions))return E_NOINTERFACE;
        *out=static_cast<ICoreWebView2EnvironmentOptions*>(this); AddRef();return S_OK;
    }
    ULONG STDMETHODCALLTYPE AddRef() override{return ++refs;}
    ULONG STDMETHODCALLTYPE Release() override{auto n=--refs;if(!n)delete this;return n;}
    HRESULT STDMETHODCALLTYPE get_AdditionalBrowserArguments(LPWSTR* value) override{
        return SHStrDupW(L"--host-resolver-rules=\"MAP * ~NOTFOUND\" --disable-background-networking",value);
    }
    HRESULT STDMETHODCALLTYPE get_Language(LPWSTR* value) override{*value=nullptr;return S_OK;}
    HRESULT STDMETHODCALLTYPE get_TargetCompatibleBrowserVersion(LPWSTR* value) override{return SHStrDupW(L"126.0.2592.51",value);}
    HRESULT STDMETHODCALLTYPE get_AllowSingleSignOnUsingOSPrimaryAccount(BOOL* value) override{*value=FALSE;return S_OK;}
    HRESULT STDMETHODCALLTYPE put_AdditionalBrowserArguments(LPCWSTR) override{return E_ACCESSDENIED;}
    HRESULT STDMETHODCALLTYPE put_Language(LPCWSTR) override{return E_ACCESSDENIED;}
    HRESULT STDMETHODCALLTYPE put_TargetCompatibleBrowserVersion(LPCWSTR) override{return E_ACCESSDENIED;}
    HRESULT STDMETHODCALLTYPE put_AllowSingleSignOnUsingOSPrimaryAccount(BOOL) override{return E_ACCESSDENIED;}
};
constexpr wchar_t origin[]=L"https://controls.invalid/";
#ifdef CLOUDSTREAM_INTERNAL_PLAYER
const char page[]=
#include "player.inc"
;
#else
const char page[]=R"UI(<!doctype html><meta charset=utf-8>
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<style>body{margin:0;color:white;font:16px Segoe UI}footer{position:fixed;bottom:0;width:100%;padding:22px;box-sizing:border-box;background:linear-gradient(transparent,#080b16ef);text-align:center}
button{border:0;color:white;background:#353951;border-radius:18px;padding:9px 15px;margin:4px;font:inherit}
button:hover,#play{background:#5454e6}input{width:100%;accent-color:#9092ff}</style>
<footer><input type=range min=0 max=1000 value=0 id=bar aria-label="Seek">
<button data-code=7>Back</button><button data-code=2>−10 s</button><button id=play data-code=1>Play</button>
<button data-code=3>+10 s</button><span id=clock></span><button id=mute data-code=4>Mute</button>
<button data-code=5>Fullscreen</button></footer>
<script>
const bridge=window.chrome.webview, send=value=>bridge.postMessage(String(value));
document.querySelectorAll('button').forEach(b=>b.onclick=()=>send(b.dataset.code));
let dragging=false;
bar.oninput=()=>dragging=true;
bar.onchange=()=>{send(100+Number(bar.value));dragging=false};
const time=x=>Math.floor(x/60)+':'+String(Math.floor(x%60)).padStart(2,'0');
bridge.addEventListener('message',e=>{
 const [p,d,paused,m]=e.data;
 clock.textContent=time(p)+' / '+time(d);
 if(!dragging)bar.value=d?1000*p/d:0;
 play.textContent=paused?'Play':'Pause'; mute.textContent=m?'Unmute':'Mute';
});
window.onkeydown=e=>{
 const code={Space:1,ArrowLeft:2,ArrowRight:3,KeyM:4,F11:5,Escape:6}[e.code];
 if(code){e.preventDefault();if(!e.repeat)send(code)}
};
send(8)
</script>)UI";
#endif

// WebMessageAsJson preserves embedded NUL escapes. Accept only canonical decimal strings.
int commandCode(std::wstring_view json){
    if(json.size()<3||json.size()>6||json.front()!=L'"'||json.back()!=L'"'||json[1]==L'0')return 0;
    int code=0;
    for(wchar_t digit:json.substr(1,json.size()-2)){
        if(digit<L'0'||digit>L'9')return 0;
        code=code*10+digit-L'0';
    }
#ifdef CLOUDSTREAM_INTERNAL_PLAYER
    if ((code>=9&&code<=16)||(code>=19&&code<=35)||(code>=1200&&code<=1300)||(code>=1400&&code<=1463)||
        (code>=1500&&code<=1564)||(code>=1600&&code<=1663)||(code>=2000&&code<=2999))return code;
#endif
    return ((code>=1&&code<=8)||(code>=100&&code<=1100))?code:0;
}
struct Player {
    std::shared_ptr<int> lifetime=std::make_shared<int>(0);
    std::atomic<bool> failed{};
    ComPtr<ICoreWebView2Environment> environment;
    bool served=false;
    EventRegistrationToken navigation{},popup{},messages{},requests{},processFailure{};

    bool denied=false;
    mpv_handle* handle{};
    HWND host{},container{};
#ifdef CLOUDSTREAM_INTERNAL_PLAYER
    WINDOWPLACEMENT placement{sizeof(WINDOWPLACEMENT)};
    LONG_PTR frameStyle{};
    // STA only. WebView owns its CSS cursor. Cover uncovered native video
    // without changing the cursor display count or system cursor settings.
    bool idleCursor=false, nativeHidden=false, active=false;
    ULONGLONG focusUntil{}, nextFocus{};
    POINT lastPoint{};
    void restoreCursor(){
        if(nativeHidden){SetCursor(LoadCursorW(nullptr,MAKEINTRESOURCEW(32512)));nativeHidden=false;}
    }
    void updateCursor(){
        POINT pt{};
        if(!idleCursor||GetForegroundWindow()!=host||!GetCursorPos(&pt)){
            restoreCursor();return;
        }
        if(pt.x!=lastPoint.x||pt.y!=lastPoint.y){
            idleCursor=false;
            restoreCursor();
            view->PostWebMessageAsJson(L"{\"nativeMove\":true}");
            return;
        }
        HWND target=WindowFromPoint(pt);
        wchar_t name[32]{};
        if(target==container||(GetParent(target)==container&&GetClassNameW(target,name,32)&&!wcscmp(name,L"mpv"))){
            SetCursor(nullptr);nativeHidden=true;
        }else restoreCursor();
    }
    // AWT can restack the canvas after readiness. mpv can create its child
    // after the controller. Correct only inversions, without changing focus.
    void checkStacking() {
        constexpr UINT flags=SWP_NOMOVE|SWP_NOSIZE|SWP_NOACTIVATE|SWP_ASYNCWINDOWPOS;
        if(GetWindow(container,GW_HWNDPREV) &&
           !SetWindowPos(container,HWND_TOP,0,0,0,0,flags)) failed=true;
        HWND front=GetTopWindow(container);
        if(front && GetWindow(front,GW_HWNDNEXT)){
            wchar_t name[32]{};
            if(GetClassNameW(front,name,32) && !wcscmp(name,L"mpv") &&
               !SetWindowPos(front,HWND_BOTTOM,0,0,0,0,flags)) failed=true;
        }
    }
#endif
    std::thread ui;
    HANDLE created=CreateEventW(nullptr,TRUE,FALSE,nullptr);
    std::atomic<bool> closing{},started{},ready{};
    std::mutex lock;
    std::deque<int> keys;
    std::wstring state, metadata;
    bool navigated=false;
    std::atomic<bool> loaded{};
    ComPtr<ICoreWebView2Controller> controller;
    ComPtr<ICoreWebView2> view;
    void message(ICoreWebView2WebMessageReceivedEventArgs* args){
        LPWSTR source=nullptr,json=nullptr;
        int code=0;
        if(served && !closing && SUCCEEDED(args->get_Source(&source)) && source &&
           !wcscmp(source,origin) && SUCCEEDED(args->get_WebMessageAsJson(&json)) && json)
            code=commandCode(json);
        CoTaskMemFree(source);CoTaskMemFree(json);
        if(!loaded && code==8){
            controller->MoveFocus(COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC);
#ifdef CLOUDSTREAM_INTERNAL_PLAYER
            checkStacking();
            auto timing=L"{\"doubleTime\":"+std::to_wstring(GetDoubleClickTime())+L"}";
            view->PostWebMessageAsJson(timing.c_str());
#endif
            loaded=true;
            (void)0;
#ifdef CLOUDSTREAM_INTERNAL_PLAYER
        }else if(loaded && (code==31||code==32)){
            idleCursor=code==31 && GetCursorPos(&lastPoint);
            updateCursor();
#endif
        }else if(loaded && code && code!=8){
            std::lock_guard guard(lock);
            if(keys.size()<16)keys.push_back(code);
        }else (void)0;
    }
    HRESULT resource(ICoreWebView2WebResourceRequestedEventArgs* args){
        ComPtr<ICoreWebView2WebResourceRequest> request;
        LPWSTR uri=nullptr,method=nullptr;
        COREWEBVIEW2_WEB_RESOURCE_CONTEXT kind{};
        bool allowed=navigated && !served && !closing &&
            SUCCEEDED(args->get_ResourceContext(&kind)) && kind==COREWEBVIEW2_WEB_RESOURCE_CONTEXT_DOCUMENT &&
            SUCCEEDED(args->get_Request(&request)) && request &&
            SUCCEEDED(request->get_Uri(&uri)) && uri && !wcscmp(uri,origin) &&
            SUCCEEDED(request->get_Method(&method)) && method && !wcscmp(method,L"GET");
        CoTaskMemFree(uri);CoTaskMemFree(method);
        ComPtr<IStream> stream;
        if(allowed)stream.Attach(SHCreateMemStream(reinterpret_cast<const BYTE*>(page),sizeof(page)-1));
        allowed=allowed && stream;
        ComPtr<ICoreWebView2WebResourceResponse> response;
        if(FAILED(environment->CreateWebResourceResponse(stream.Get(),allowed?200:403,
            allowed?L"OK":L"Forbidden",L"Content-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff",&response)) ||
            FAILED(args->put_Response(response.Get()))){failed=true;view->Stop();return E_FAIL;}
        if(allowed)served=true;
        (void)0;
        return S_OK;
    }
    HRESULT attach(ICoreWebView2Controller* c){
        controller=c;
        ComPtr<ICoreWebView2Controller2> controller2;
        if(FAILED(controller.As(&controller2))) return E_FAIL;
        COREWEBVIEW2_COLOR transparent = {0, 0, 0, 0};
        if(FAILED(controller2->put_DefaultBackgroundColor(transparent)))return E_FAIL;
        if(FAILED(controller->get_CoreWebView2(&view)))return E_FAIL;
        ComPtr<ICoreWebView2Settings> settings;
        if(FAILED(view->get_Settings(&settings)))return E_FAIL;
        if(FAILED(settings->put_AreDefaultContextMenusEnabled(FALSE)) ||
           FAILED(settings->put_IsStatusBarEnabled(FALSE)) ||
           FAILED(settings->put_IsZoomControlEnabled(FALSE)) ||
           FAILED(settings->put_IsWebMessageEnabled(TRUE)) ||
           FAILED(settings->put_AreDevToolsEnabled(FALSE)) ||
           FAILED(settings->put_AreHostObjectsAllowed(FALSE)) ||
           FAILED(settings->put_AreDefaultScriptDialogsEnabled(FALSE)))return E_FAIL;
        auto nav=handler(ICoreWebView2NavigationStartingEventHandler,([this](auto*,auto* a){
            LPWSTR uri=nullptr;
            bool ok=!closing && !navigated && SUCCEEDED(a->get_Uri(&uri)) && uri && !wcscmp(uri,origin);
            CoTaskMemFree(uri);
            if(ok){navigated=true;return S_OK;}
            (void)0;
            return a->put_Cancel(TRUE);
        }));
        auto pop=handler(ICoreWebView2NewWindowRequestedEventHandler,([](auto*,auto* a){
            (void)0;return a->put_Handled(TRUE);
        }));
        auto msg=handler(ICoreWebView2WebMessageReceivedEventHandler,([this](auto*,auto* a){message(a);return S_OK;}));
        auto req=handler(ICoreWebView2WebResourceRequestedEventHandler,([this](auto*,auto* a){return resource(a);}));
        auto crash=handler(ICoreWebView2ProcessFailedEventHandler,([this](auto*,auto*){failed=true;return S_OK;}));
        if(FAILED(view->add_NavigationStarting(nav.Get(),&navigation))||
           FAILED(view->add_NewWindowRequested(pop.Get(),&popup))||
           FAILED(view->add_WebMessageReceived(msg.Get(),&messages))||
           FAILED(view->add_ProcessFailed(crash.Get(),&processFailure))||
           FAILED(view->AddWebResourceRequestedFilter(L"*",COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL))||
           FAILED(view->add_WebResourceRequested(req.Get(),&requests)))return E_FAIL;
        RECT bounds;
        GetClientRect(container,&bounds);
        controller->put_Bounds(bounds);
        controller->put_IsVisible(TRUE);
        controller->MoveFocus(COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC);
        return view->Navigate(origin);
    }
    void browser(){
        wchar_t data[MAX_PATH]{};
        auto n=GetEnvironmentVariableW(L"LOCALAPPDATA",data,MAX_PATH);
        if(!n||n>=MAX_PATH){failed=true;return;}
        // Dedicated to the bundled player only. Never share the provider browser profile.
        auto profile=std::wstring(data)+L"\\CloudStream-Player-WebView2";
        auto make=reinterpret_cast<decltype(&CreateCoreWebView2EnvironmentWithOptions)>(
            GetProcAddress(GetModuleHandleW(L"WebView2Loader.dll"),"CreateCoreWebView2EnvironmentWithOptions"));
        auto env=handler(ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler,([this](HRESULT hr,auto* e){
            if(closing)return S_OK;
            if(!e||FAILED(hr)){failed=true;return E_FAIL;}
            environment=e;
            LPWSTR version=nullptr;
            e->get_BrowserVersionString(&version);
            if(version)(void)0;
            CoTaskMemFree(version);
            auto done=handler(ICoreWebView2CreateCoreWebView2ControllerCompletedHandler,([this](HRESULT result,auto* c){
                if(closing)return S_OK;
                if(c&&SUCCEEDED(result))result=attach(c);
                if(!c||FAILED(result))failed=true;
                (void)0;return result;
            }));
            auto result=e->CreateCoreWebView2Controller(container,done.Get());
            if(FAILED(result))failed=true;
            return result;
        }));
        ComPtr<ICoreWebView2EnvironmentOptions> options;
        options.Attach(new LocalOptions());
        auto hr=make?make(nullptr,profile.c_str(),options.Get(),env.Get()):E_FAIL;
        if(FAILED(hr)){failed=true;(void)0;}
    }
    void run(){
        if(FAILED(CoInitializeEx(nullptr,COINIT_APARTMENTTHREADED))){SetEvent(created);return;}
        RECT r{};
        GetClientRect(host,&r);
        container=CreateWindowExW(0,L"STATIC",L"",WS_CHILD|WS_VISIBLE|WS_CLIPSIBLINGS|WS_CLIPCHILDREN,
            0,0,r.right,r.bottom,host,nullptr,GetModuleHandleW(nullptr),nullptr);
        SetEvent(created);
        bool requested=false;
        std::wstring last;
        while(!closing && IsWindow(container)){
            MSG m;
            while(PeekMessage(&m,nullptr,0,0,PM_REMOVE)){TranslateMessage(&m);DispatchMessage(&m);}
            if(started&&!requested){requested=true;browser();}
            RECT b{};
            if(GetClientRect(host,&b)&&b.right&&b.bottom&&!EqualRect(&b,&r)){
                r=b;SetWindowPos(container,HWND_TOP,0,0,b.right,b.bottom,SWP_NOACTIVATE);
                if(controller)controller->put_Bounds(b);
            }
            if(loaded){
#ifdef CLOUDSTREAM_INTERNAL_PLAYER
                checkStacking();
                // AWT may take keyboard focus when the frame is restored.
                const bool foreground=GetForegroundWindow()==host&&!IsIconic(host);
                const auto now=GetTickCount64();
                if(foreground&&!active)focusUntil=now+1500;
                if(foreground&&now<focusUntil&&now>=nextFocus){
                    GUITHREADINFO info{sizeof(GUITHREADINFO)};
                    if(GetGUIThreadInfo(0,&info)&&info.hwndFocus&&
                       GetAncestor(info.hwndFocus,GA_ROOT)==host&&!IsChild(container,info.hwndFocus)){
                        controller->MoveFocus(COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC);
                    }
                    nextFocus=now+150;
                }
                active=foreground;
                if(!active)idleCursor=false;
                updateCursor();
#endif
                std::wstring next, catalog;
                {std::lock_guard guard(lock);next=state;catalog.swap(metadata);}
                if(!catalog.empty())view->PostWebMessageAsJson(catalog.c_str());
                if(next!=last){view->PostWebMessageAsJson(next.c_str());last=next;}
            }
            MsgWaitForMultipleObjects(0,nullptr,FALSE,30,QS_ALLINPUT);
        }
#ifdef CLOUDSTREAM_INTERNAL_PLAYER
        restoreCursor();
#endif
        failed=true;
        lifetime.reset();
        if(view){
            view->remove_WebMessageReceived(messages);
            view->remove_ProcessFailed(processFailure);
            view->remove_NewWindowRequested(popup);
            view->remove_NavigationStarting(navigation);
            view->remove_WebResourceRequested(requests);
        }
        if(controller)controller->Close();
        view.Reset();controller.Reset();environment.Reset();
        if(IsWindow(container))DestroyWindow(container);
        (void)0;
        CoUninitialize();
    }
    ~Player(){
        if(handle)mpv_terminate_destroy(handle);
        closing=true;
        if(ui.joinable())ui.join();
        if(created)CloseHandle(created);
    }
};
Player &player(jlong ptr){return *reinterpret_cast<Player*>(ptr);}
double property(Player &p, const char *name) {
    double value = 0;
    mpv_get_property(p.handle, name, MPV_FORMAT_DOUBLE, &value);
    return value;
}

int flag(Player &p, const char *name) {
    int value = 0;
    mpv_get_property(p.handle, name, MPV_FORMAT_FLAG, &value);
    return value;
}
}

#ifdef CLOUDSTREAM_INTERNAL_PLAYER
#define JNI_METHOD(name) Java_com_lagradost_cloudstream4_ui_player_windows_NativeMpv_##name
#else
#define JNI_METHOD(name) Java_com_lagradost_cloudstream4_ui_player_NativeMpv_##name
#endif
// Keep the STA, WebView and fullscreen HWND alive across source changes.
// Each generation gets a fresh engine so headers, events and tracks cannot leak.
static bool startEngine(Player *p){
    p->handle=mpv_create();
    if(!p->handle)return false;
    auto wid=std::to_string(reinterpret_cast<uintptr_t>(p->container));
    const char *options[][2]={{"wid",wid.c_str()},{"vo","gpu"},{"gpu-api","d3d11"},{"hwdec","d3d11va"},
        {"config","no"},{"load-scripts","no"},{"osc","no"},{"input-default-bindings","no"},
        {"input-vo-keyboard","no"},{"idle","yes"},{"keep-open","yes"},{"ytdl","no"},
        {"autoload-files","no"},{"sub-auto","no"},{"audio-file-auto","no"},{"osd-level","0"},{"pause","yes"},{"framedrop","vo"}};
    for(auto &o:options)if(mpv_set_option_string(p->handle,o[0],o[1])<0)return false;
    if(mpv_initialize(p->handle)<0)return false;
#ifdef CLOUDSTREAM_INTERNAL_PLAYER
    mpv_request_log_messages(p->handle,"warn");
#endif
    return true;
}

extern "C" {

#ifdef CLOUDSTREAM_INTERNAL_PLAYER
JNIEXPORT jboolean JNICALL JNI_METHOD(controlsReady)(JNIEnv*,jobject,jlong ptr){
    return player(ptr).loaded;
}
JNIEXPORT jboolean JNICALL JNI_METHOD(beginMedia)(JNIEnv*,jobject,jlong ptr){
    auto &p=player(ptr);
    if(p.handle)return false;
    p.ready=false;
    p.denied=false;
    if(startEngine(&p))return true;
    if(p.handle)mpv_terminate_destroy(p.handle);
    p.handle=nullptr;
    return false;
}
JNIEXPORT void JNICALL JNI_METHOD(endMedia)(JNIEnv*,jobject,jlong ptr){
    auto &p=player(ptr);
    if(p.handle)mpv_terminate_destroy(p.handle);
    p.handle=nullptr;
    p.ready=false;
}
#endif

JNIEXPORT jlong JNICALL JNI_METHOD(create)(JNIEnv*,jobject,jlong host){
    auto p=std::make_unique<Player>();
    p->host=reinterpret_cast<HWND>(host);
#ifdef CLOUDSTREAM_INTERNAL_PLAYER
    p->host=GetAncestor(p->host,GA_ROOT);
#endif
    if(!IsWindow(p->host)||!p->created)return 0;
    try { p->ui=std::thread([s=p.get()]{s->run();}); } catch (...) {return 0;}
    if(WaitForSingleObject(p->created,5000)!=WAIT_OBJECT_0||!p->container)return 0;
#ifndef CLOUDSTREAM_INTERNAL_PLAYER
    if(!startEngine(p.get()))return 0;
#endif
    p->started=true;
    return reinterpret_cast<jlong>(p.release());
}
#ifdef CLOUDSTREAM_INTERNAL_PLAYER
// Preserve the same top-level HWND and all its children. AWT logical bounds
// can be clamped to the work area when the decorated frame is maximized.
JNIEXPORT jboolean JNICALL JNI_METHOD(fullscreen)(JNIEnv*,jobject,jlong ptr,jboolean enter){
    auto &p=player(ptr);
    const HWND w=p.host;
    if(!IsWindow(w))return false;
    if(enter && !p.frameStyle){
        MONITORINFO info{sizeof(MONITORINFO)};
        if(!GetMonitorInfoW(MonitorFromWindow(w,MONITOR_DEFAULTTONEAREST),&info) ||
           !GetWindowPlacement(w,&p.placement))return false;
        const RECT r=info.rcMonitor;
        p.frameStyle=GetWindowLongPtrW(w,GWL_STYLE);
        if(IsZoomed(w))ShowWindow(w,SW_RESTORE);
        SetWindowLongPtrW(w,GWL_STYLE,(p.frameStyle & ~(WS_OVERLAPPEDWINDOW|WS_MAXIMIZE))|WS_POPUP);
        if(SetWindowPos(w,HWND_TOP,r.left,r.top,r.right-r.left,r.bottom-r.top,
                        SWP_FRAMECHANGED|SWP_NOOWNERZORDER))return true;
    }
    if(p.frameStyle){
        SetWindowLongPtrW(w,GWL_STYLE,p.frameStyle & ~WS_MAXIMIZE);
        SetWindowPos(w,nullptr,0,0,0,0,SWP_FRAMECHANGED|SWP_NOSIZE|SWP_NOMOVE|SWP_NOZORDER|SWP_NOACTIVATE);
        SetWindowPlacement(w,&p.placement);
        p.frameStyle=0;
    }
    return false;
}
#endif
JNIEXPORT jboolean JNICALL JNI_METHOD(ready)(JNIEnv*,jobject,jlong ptr){return player(ptr).ready && player(ptr).loaded;}
JNIEXPORT jint JNICALL JNI_METHOD(action)(JNIEnv*,jobject,jlong ptr){
    auto &p=player(ptr);
    std::lock_guard guard(p.lock);
    if(p.failed||p.closing)return -1;
    if(p.keys.empty())return 0;
    int code=p.keys.front();p.keys.pop_front();
    (void)0;
    return code;
}
JNIEXPORT jint JNICALL JNI_METHOD(command)(JNIEnv *env, jobject, jlong ptr, jbyteArray name, jbyteArray value) {
    char first[32]{};
    char argument[8192]{};
    const auto nameSize = env->GetArrayLength(name);
    const auto valueSize = env->GetArrayLength(value);
    if (nameSize >= sizeof(first) || valueSize >= sizeof(argument)) return -1;
    env->GetByteArrayRegion(name, 0, nameSize, reinterpret_cast<jbyte *>(first));
    env->GetByteArrayRegion(value, 0, valueSize, reinterpret_cast<jbyte *>(argument));
    const char *args[] = {first, valueSize ? argument : nullptr, nullptr};
    return mpv_command_async(player(ptr).handle, !strcmp(first,"loadfile") ? 1 : 0, args);
}

#ifdef CLOUDSTREAM_INTERNAL_PLAYER
// These are video-output options. Do not resize the host, overlay or subtitle plane.
JNIEXPORT jboolean JNICALL JNI_METHOD(resize)(JNIEnv*,jobject,jlong ptr,jboolean aspect,jboolean fill){
    auto *mpv=player(ptr).handle;
    if(!mpv || (!aspect && fill))return false;
    int previousAspect=1;
    double previousScan=0;
    if(mpv_get_property(mpv,"keepaspect",MPV_FORMAT_FLAG,&previousAspect)<0 ||
       mpv_get_property(mpv,"panscan",MPV_FORMAT_DOUBLE,&previousScan)<0)return false;
    int keep=aspect?1:0, actualKeep=0;
    double scan=fill?1.0:0.0, actualScan=0;
    if(mpv_set_property(mpv,"keepaspect",MPV_FORMAT_FLAG,&keep)>=0 &&
       mpv_set_property(mpv,"panscan",MPV_FORMAT_DOUBLE,&scan)>=0 &&
       mpv_get_property(mpv,"keepaspect",MPV_FORMAT_FLAG,&actualKeep)>=0 &&
       mpv_get_property(mpv,"panscan",MPV_FORMAT_DOUBLE,&actualScan)>=0 &&
       actualKeep==keep && actualScan==scan)return true;
    mpv_set_property(mpv,"keepaspect",MPV_FORMAT_FLAG,&previousAspect);
    mpv_set_property(mpv,"panscan",MPV_FORMAT_DOUBLE,&previousScan);
    return false;
}
#endif

JNIEXPORT jint JNICALL JNI_METHOD(set)(JNIEnv *env, jobject, jlong ptr, jstring name, jstring value) {
    auto *key = env->GetStringUTFChars(name, nullptr);
    auto *arg = env->GetStringUTFChars(value, nullptr);
    if (!key || !arg) {
        if (key) env->ReleaseStringUTFChars(name, key);
        if (arg) env->ReleaseStringUTFChars(value, arg);
        return -1;
    }
    int result;
    if (std::strcmp(key, "pause") == 0 || std::strcmp(key, "mute") == 0) {
        int enabled = std::strcmp(arg, "yes") == 0;
        result = mpv_set_property_async(player(ptr).handle, 0, key, MPV_FORMAT_FLAG, &enabled);
    } else {
        result = mpv_set_property_async(player(ptr).handle, 0, key, MPV_FORMAT_STRING, &arg);
    }
    env->ReleaseStringUTFChars(name, key);
    env->ReleaseStringUTFChars(value, arg);
    return result;
}

JNIEXPORT jdoubleArray JNICALL JNI_METHOD(sample)(JNIEnv *env, jobject, jlong ptr) {
    auto &p = player(ptr);
    int terminal = 0;
    bool audioOnly = false;
    for (;;) {
        const auto *event = mpv_wait_event(p.handle, 0);
        if (event->event_id == MPV_EVENT_NONE) break;
#ifdef CLOUDSTREAM_INTERNAL_PLAYER
        // Adaptive HTTP errors arrive through FFmpeg. Never forward log text.
        if(event->event_id==MPV_EVENT_LOG_MESSAGE){
            auto *log=static_cast<const mpv_event_log_message*>(event->data);
            std::string_view line(log->text);
            if(line.find("HTTP error 401")!=line.npos || line.find("HTTP error 403")!=line.npos ||
               line.find("401 Unauthorized")!=line.npos || line.find("403 Forbidden")!=line.npos)
                p.denied=true;
        }
        if(event->event_id==MPV_EVENT_COMMAND_REPLY && event->reply_userdata==1 && event->error<0)terminal=-1;
#endif
        if(event->event_id==MPV_EVENT_PLAYBACK_RESTART)p.ready=true;
        if (event->event_id == MPV_EVENT_FILE_LOADED) {
            int64_t videoTrack = 0;
            audioOnly = mpv_get_property(p.handle, "vid", MPV_FORMAT_INT64, &videoTrack) < 0 || videoTrack <= 0;
        }
        if (event->event_id == MPV_EVENT_END_FILE) {
            const auto *end = static_cast<const mpv_event_end_file *>(event->data);
            terminal = end->reason == MPV_END_FILE_REASON_ERROR ? -1 : (end->reason == MPV_END_FILE_REASON_EOF ? 1 : 0);
#ifdef CLOUDSTREAM_INTERNAL_PLAYER
            if (terminal < 0 && (end->error == MPV_ERROR_UNKNOWN_FORMAT || end->error == MPV_ERROR_UNSUPPORTED))
                terminal = -3;
#endif
        }
    }
    const jdouble values[] = {property(p, "time-pos"), property(p, "duration"),
        property(p, "volume"), property(p, "speed"), static_cast<double>(flag(p, "pause")),
        static_cast<double>(flag(p, "mute")), static_cast<double>(flag(p, "paused-for-cache")),
        property(p, "frame-drop-count"), static_cast<double>(terminal<0 && p.denied ? -2 : terminal),
        property(p,"decoder-frame-drop-count"), property(p,"mistimed-frame-count"),
        property(p,"vo-delayed-frame-count"), property(p,"estimated-frame-number"),
        static_cast<double>(audioOnly)};
#ifndef CLOUDSTREAM_INTERNAL_PLAYER
    wchar_t text[128];
    swprintf(text,128,L"[%d,%d,%d,%d]",int(values[0]),int(values[1]),int(values[4]),int(values[5]));
    {std::lock_guard guard(p.lock);p.state=text;}
#endif
    auto result = env->NewDoubleArray(14);
    if (result) env->SetDoubleArrayRegion(result, 0, 14, values);
    return result;
}

#ifdef CLOUDSTREAM_INTERNAL_PLAYER
JNIEXPORT void JNICALL JNI_METHOD(publish)(JNIEnv* env,jobject,jlong ptr,jstring value,jboolean catalog){
    const auto length=env->GetStringLength(value);
    if(length<=0||length>1048576)return;
    const auto *data=env->GetStringChars(value,nullptr);
    if(!data)return;
    std::wstring packet(reinterpret_cast<const wchar_t*>(data),length);
    env->ReleaseStringChars(value,data);
    auto &p=player(ptr);
    std::lock_guard guard(p.lock);
    (catalog?p.metadata:p.state).swap(packet);
}
#endif
JNIEXPORT jstring JNICALL JNI_METHOD(info)(JNIEnv *env, jobject, jlong ptr, jstring name) {
    auto *key = env->GetStringUTFChars(name, nullptr);
    if (!key) return nullptr;
    auto *value = mpv_get_property_string(player(ptr).handle, key);
    env->ReleaseStringUTFChars(name, key);
    auto result = env->NewStringUTF(value ? value : "unavailable");
    mpv_free(value);
    return result;
}

JNIEXPORT void JNICALL JNI_METHOD(close)(JNIEnv *, jobject, jlong ptr) {
    delete &player(ptr);
}
}
