/*
 * Runs the JNI wrapper's event thread (libmpv-android's event.cpp, with wrapper.patch) on a
 * desktop against a stand-in JNIEnv that keeps JNI's rule for exceptions as CheckJNI does:
 * while an exception thrown by Java is pending, only the functions that handle exceptions
 * (and DeleteLocalRef) may be called. A call into the app that throws leaves its exception
 * pending on the thread that called; the stand-in counts every other call made then, and,
 * as a VM without CheckJNI does, makes it fail (a callback is not delivered, a string is
 * not made).
 *
 * The stand-in app throws from each of its three callbacks once (logMessage, eventProperty,
 * event), then takes everything. The check: no call was made with an exception pending,
 * every event mpv sent after a throw reached the app, and the thread ended with none
 * pending (it would go with the thread when it detaches).
 *
 * Built and run by run.sh beside it (group `wrapper`); exit status 0 = passed.
 */
#include <jni.h>

#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include <mpv/client.h>

// ---------------------------------------------------------------------------------------
// mpv: a list of events, then the end of the thread.

struct MPVInstance;
static MPVInstance *the_instance;
static std::vector<mpv_event> events;
static size_t next_event;
static mpv_event none_event;

extern "C" mpv_event *mpv_wait_event(mpv_handle *, double);
extern "C" const char *mpv_event_name(mpv_event_id) { return "an event"; }

// ---------------------------------------------------------------------------------------
// The stand-in VM.

static bool pending;            // an exception thrown by Java and not cleared
static int forbidden;           // calls made while one was pending
static int described, cleared;
static std::vector<std::string> heard;  // what the app was handed
static int throws_left[3] = {1, 1, 1};  // logMessage, eventProperty, event: throw once each
static bool detached_with_pending;

static jmethodID const LOG = (jmethodID)1, PROP_S = (jmethodID)2, PROP_SS = (jmethodID)3,
                       PROP_B = (jmethodID)4, PROP_L = (jmethodID)5, PROP_D = (jmethodID)6,
                       EVENT = (jmethodID)7;

static bool allowed(const char *what)
{
    if (!pending)
        return true;
    forbidden++;
    printf("    a JNI call with an exception pending: %s\n", what);
    return false;
}

static jboolean f_ExceptionCheck(JNIEnv *) { return pending; }
static jthrowable f_ExceptionOccurred(JNIEnv *) { return pending ? (jthrowable)1 : nullptr; }
static void f_ExceptionDescribe(JNIEnv *)
{
    if (pending) {
        described++;
        pending = false; // the JNI spec: cleared as a side effect
    }
}
static void f_ExceptionClear(JNIEnv *)
{
    if (pending)
        cleared++;
    pending = false;
}
static void f_DeleteLocalRef(JNIEnv *, jobject) {}

static std::vector<std::string> strings;
static jstring f_NewStringUTF(JNIEnv *, const char *s)
{
    if (!allowed("NewStringUTF"))
        return nullptr;
    strings.push_back(s);
    return (jstring)(intptr_t)strings.size(); // 1-based
}
static std::string str(jobject o) { return o ? strings[(intptr_t)o - 1] : std::string("(null)"); }

static void f_CallVoidMethodV(JNIEnv *, jobject, jmethodID m, va_list va)
{
    if (!allowed("CallVoidMethod"))
        return;
    std::string what;
    int kind;
    if (m == LOG) {
        jstring prefix = va_arg(va, jstring);
        int level = va_arg(va, jint);
        jstring text = va_arg(va, jstring);
        what = "log " + str(prefix) + " " + std::to_string(level) + " " + str(text);
        kind = 0;
    } else if (m == EVENT) {
        what = "event " + std::to_string(va_arg(va, jint));
        kind = 2;
    } else {
        jstring name = va_arg(va, jstring);
        what = "property " + str(name);
        if (m == PROP_SS)
            what += " = " + str(va_arg(va, jstring));
        else if (m == PROP_L)
            what += " = " + std::to_string(va_arg(va, jlong));
        kind = 1;
    }
    if (throws_left[kind] > 0) {
        throws_left[kind]--;
        pending = true; // the app's callback threw: nothing of it was done
        return;
    }
    heard.push_back(what);
}

static jint vm_DetachCurrentThread(JavaVM *)
{
    detached_with_pending = pending;
    return JNI_OK;
}

static JNINativeInterface iface;
static JNIEnv env_obj;
static JNIInvokeInterface vm_iface;
static JavaVM vm_obj;

// What jni_utils.cpp gives event.cpp.
bool acquire_jni_env(JavaVM *, JNIEnv **env)
{
    *env = &env_obj;
    return true;
}
jmethodID mpv_MPVLib_eventProperty_S = PROP_S, mpv_MPVLib_eventProperty_Sb = PROP_B,
          mpv_MPVLib_eventProperty_Sl = PROP_L, mpv_MPVLib_eventProperty_Sd = PROP_D,
          mpv_MPVLib_eventProperty_SS = PROP_SS, mpv_MPVLib_event = EVENT,
          mpv_MPVLib_logMessage_SiS = LOG;
jclass java_Integer, java_Double, java_Boolean, mpv_MPVLib;
jmethodID java_Integer_init, java_Double_init, java_Boolean_init;

#define UTIL_EXTERN extern
#include "event.cpp"

extern "C" mpv_event *mpv_wait_event(mpv_handle *, double)
{
    if (next_event < events.size())
        return &events[next_event++];
    the_instance->event_thread_request_exit = true;
    return &none_event;
}

// ---------------------------------------------------------------------------------------

static mpv_event_log_message logs[3];
static mpv_event_property props[3];
static const char *strval[2] = {"hevc", "1080"};
static int64_t intval = 42;

int main()
{
    iface.ExceptionCheck = f_ExceptionCheck;
    iface.ExceptionOccurred = f_ExceptionOccurred;
    iface.ExceptionDescribe = f_ExceptionDescribe;
    iface.ExceptionClear = f_ExceptionClear;
    iface.DeleteLocalRef = f_DeleteLocalRef;
    iface.NewStringUTF = f_NewStringUTF;
    iface.CallVoidMethodV = f_CallVoidMethodV;
    env_obj.functions = &iface;
    vm_iface.DetachCurrentThread = vm_DetachCurrentThread;
    vm_obj.functions = &vm_iface;

    // What mpv sends: each callback is first asked once while the app throws from it.
    for (int i = 0; i < 3; i++)
        logs[i] = mpv_event_log_message{"cplayer", "v", strdup(("line " + std::to_string(i)).c_str()), MPV_LOG_LEVEL_V};
    props[0] = mpv_event_property{"video-codec", MPV_FORMAT_STRING, &strval[0]};
    props[1] = mpv_event_property{"height", MPV_FORMAT_INT64, &intval};
    props[2] = mpv_event_property{"codec", MPV_FORMAT_STRING, &strval[1]};
    auto log = [](int i) { mpv_event e{}; e.event_id = MPV_EVENT_LOG_MESSAGE; e.data = &logs[i]; return e; };
    auto prop = [](int i) { mpv_event e{}; e.event_id = MPV_EVENT_PROPERTY_CHANGE; e.data = &props[i]; return e; };
    auto ev = [](mpv_event_id id) { mpv_event e{}; e.event_id = id; return e; };
    events = {log(0), log(1), prop(0), prop(1), ev(MPV_EVENT_START_FILE), ev(MPV_EVENT_FILE_LOADED),
              log(2), prop(2), ev(MPV_EVENT_PLAYBACK_RESTART)};
    // The app throws from the first of each: what reaches it is the rest.
    std::vector<std::string> want = {"log cplayer 50 line 1", "property height = 42", "event 8",
                                     "log cplayer 50 line 2", "property codec = 1080", "event 21"};

    MPVInstance instance{};
    the_instance = &instance;
    instance.vm = &vm_obj;
    event_thread(&instance);

    bool same = heard == want;
    bool ok = forbidden == 0 && same && !detached_with_pending && (described + cleared) >= 3;
    printf("%s the event thread goes on after a call into the app threw (logMessage, eventProperty, event each once): "
           "%d JNI calls with an exception pending, %zu of %zu later events reached the app%s, %d exceptions logged and cleared, "
           "%s pending when the thread detached\n",
           ok ? "PASS" : "FAIL", forbidden, heard.size(), want.size(), same ? "" : " (not the ones sent)",
           described, detached_with_pending ? "one" : "none");
    if (!same)
        for (auto &h : heard)
            printf("    heard: %s\n", h.c_str());
    printf("%s\n", ok ? "all passed" : "FAILED");
    return ok ? 0 : 1;
}
