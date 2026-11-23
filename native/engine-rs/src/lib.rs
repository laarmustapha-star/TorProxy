mod engine;

use engine::EngineHandle;
use jni::objects::{JObject, JString};
use jni::sys::{jint, jlong, jstring};
use jni::JNIEnv;

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_proxyclient_engine_NativeProxyEngine_nativeCreate(
    env: JNIEnv<'_>,
    _thiz: JObject<'_>,
    callback: JObject<'_>,
) -> jlong {
    let Ok(vm) = env.get_java_vm() else {
        return 0;
    };
    let Ok(global_callback) = env.new_global_ref(callback) else {
        return 0;
    };
    let handle = EngineHandle::new(vm, global_callback);
    Box::into_raw(Box::new(handle)) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_proxyclient_engine_NativeProxyEngine_nativeStart(
    mut env: JNIEnv<'_>,
    _thiz: JObject<'_>,
    handle_ptr: jlong,
    tun_fd: jint,
    config_json: JString<'_>,
) -> jint {
    if handle_ptr == 0 {
        return -101;
    }
    let Ok(config_json) = env.get_string(&config_json) else {
        return -102;
    };
    let config_json = config_json.to_string_lossy().into_owned();
    let handle = unsafe { &mut *(handle_ptr as *mut EngineHandle) };
    handle.start(tun_fd, &config_json)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_proxyclient_engine_NativeProxyEngine_nativeStop(
    _env: JNIEnv<'_>,
    _thiz: JObject<'_>,
    handle_ptr: jlong,
) {
    if handle_ptr == 0 {
        return;
    }
    let handle = unsafe { &mut *(handle_ptr as *mut EngineHandle) };
    handle.stop();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_proxyclient_engine_NativeProxyEngine_nativeGetVersion(
    env: JNIEnv<'_>,
    _thiz: JObject<'_>,
    handle_ptr: jlong,
) -> jstring {
    let value = if handle_ptr == 0 {
        engine::ENGINE_VERSION
    } else {
        let handle = unsafe { &*(handle_ptr as *mut EngineHandle) };
        handle.version()
    };
    match env.new_string(value) {
        Ok(value) => value.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_example_proxyclient_engine_NativeProxyEngine_nativeDestroy(
    _env: JNIEnv<'_>,
    _thiz: JObject<'_>,
    handle_ptr: jlong,
) {
    if handle_ptr == 0 {
        return;
    }
    unsafe {
        drop(Box::from_raw(handle_ptr as *mut EngineHandle));
    }
}
