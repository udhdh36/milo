//go:build milotsnet_jni

package main

/*
#include <jni.h>
#include <stdlib.h>

static const char* milo_jstring_to_utf8(JNIEnv* env, jstring s) {
    if (s == NULL) return NULL;
    return (*env)->GetStringUTFChars(env, s, NULL);
}

static void milo_release_utf8(JNIEnv* env, jstring s, const char* utf) {
    if (s != NULL && utf != NULL) {
        (*env)->ReleaseStringUTFChars(env, s, utf);
    }
}

static jstring milo_utf8_to_jstring(JNIEnv* env, const char* utf) {
    if (utf == NULL) return (*env)->NewStringUTF(env, "");
    return (*env)->NewStringUTF(env, utf);
}
*/
import "C"

import (
	"bytes"
	"encoding/json"
	"fmt"
	"unicode/utf16"
	"unsafe"

	"milo.nexusai/daemon/internal/tsnetembed"
)

var globalEngine = tsnetembed.NewEngine(nil)

func goStringFromJString(env *C.JNIEnv, js C.jstring) string {
	if js == 0 {
		return ""
	}
	cstr := C.milo_jstring_to_utf8(env, js)
	if cstr == nil {
		return ""
	}
	defer C.milo_release_utf8(env, js, cstr)
	return C.GoString(cstr)
}

// marshalSafeASCIIJSON encodes v as JSON with all non-ASCII runes escaped as \uXXXX
// (including UTF-16 surrogate pairs) so JNI NewStringUTF never encounters Modified-UTF8 issues.
func marshalSafeASCIIJSON(v any) string {
	raw, err := json.Marshal(v)
	if err != nil {
		return `{"error":"marshal failed"}`
	}
	var out bytes.Buffer
	out.Grow(len(raw) + 16)
	for _, r := range string(raw) {
		if r >= 0x20 && r <= 0x7E {
			out.WriteByte(byte(r))
			continue
		}
		if r == '\n' || r == '\r' || r == '\t' {
			out.WriteByte(byte(r))
			continue
		}
		if r <= 0xFFFF {
			fmt.Fprintf(&out, `\u%04x`, r)
		} else {
			r1, r2 := utf16.EncodeRune(r)
			fmt.Fprintf(&out, `\u%04x\u%04x`, r1, r2)
		}
	}
	return out.String()
}

func jStringFromJSON(env *C.JNIEnv, v any) C.jstring {
	s := marshalSafeASCIIJSON(v)
	cs := C.CString(s)
	defer C.free(unsafe.Pointer(cs))
	return C.milo_utf8_to_jstring(env, cs)
}

type jniBridgeResponse struct {
	OK        bool                      `json:"ok"`
	Status    tsnetembed.StatusSnapshot `json:"status"`
	SocksAddr string                    `json:"socksAddr,omitempty"`
	SocksUser string                    `json:"socksUser,omitempty"`
	SocksPass string                    `json:"socksPass,omitempty"`
	Error     string                    `json:"error,omitempty"`
}

//export Java_com_nexusai_app_runtime_MiloTailscaleBridge_nativeStart
func Java_com_nexusai_app_runtime_MiloTailscaleBridge_nativeStart(env *C.JNIEnv, _ C.jobject, configJSON C.jstring) C.jstring {
	var cfg tsnetembed.Config
	if err := json.Unmarshal([]byte(goStringFromJString(env, configJSON)), &cfg); err != nil {
		return jStringFromJSON(env, jniBridgeResponse{
			OK:    false,
			Error: err.Error(),
		})
	}
	info, err := globalEngine.Start(cfg)
	if err != nil {
		return jStringFromJSON(env, jniBridgeResponse{
			OK:     false,
			Status: info.Status,
			Error:  err.Error(),
		})
	}
	return jStringFromJSON(env, jniBridgeResponse{
		OK:        true,
		Status:    info.Status,
		SocksAddr: info.SocksAddr,
		SocksUser: info.SocksUser,
		SocksPass: info.SocksPass,
	})
}

//export Java_com_nexusai_app_runtime_MiloTailscaleBridge_nativeStartLogin
func Java_com_nexusai_app_runtime_MiloTailscaleBridge_nativeStartLogin(env *C.JNIEnv, _ C.jobject, configJSON C.jstring) C.jstring {
	var cfg tsnetembed.Config
	if err := json.Unmarshal([]byte(goStringFromJString(env, configJSON)), &cfg); err != nil {
		return jStringFromJSON(env, jniBridgeResponse{
			OK:    false,
			Error: err.Error(),
		})
	}
	info, err := globalEngine.StartInteractiveLogin(cfg)
	if err != nil {
		return jStringFromJSON(env, jniBridgeResponse{
			OK:     false,
			Status: info.Status,
			Error:  err.Error(),
		})
	}
	return jStringFromJSON(env, jniBridgeResponse{
		OK:        true,
		Status:    info.Status,
		SocksAddr: info.SocksAddr,
		SocksUser: info.SocksUser,
		SocksPass: info.SocksPass,
	})
}

//export Java_com_nexusai_app_runtime_MiloTailscaleBridge_nativeStatus
func Java_com_nexusai_app_runtime_MiloTailscaleBridge_nativeStatus(env *C.JNIEnv, _ C.jobject) C.jstring {
	info := globalEngine.BridgeInfo()
	return jStringFromJSON(env, jniBridgeResponse{
		OK:        true,
		Status:    info.Status,
		SocksAddr: info.SocksAddr,
		SocksUser: info.SocksUser,
		SocksPass: info.SocksPass,
	})
}

//export Java_com_nexusai_app_runtime_MiloTailscaleBridge_nativeStop
func Java_com_nexusai_app_runtime_MiloTailscaleBridge_nativeStop(env *C.JNIEnv, _ C.jobject) C.jstring {
	snap := globalEngine.Stop()
	return jStringFromJSON(env, jniBridgeResponse{
		OK:     true,
		Status: snap,
	})
}

//export Java_com_nexusai_app_runtime_MiloTailscaleBridge_nativeLogout
func Java_com_nexusai_app_runtime_MiloTailscaleBridge_nativeLogout(env *C.JNIEnv, _ C.jobject, stateDir C.jstring) C.jstring {
	snap := globalEngine.Logout(goStringFromJString(env, stateDir))
	return jStringFromJSON(env, jniBridgeResponse{
		OK:     true,
		Status: snap,
	})
}

//export Java_com_nexusai_app_runtime_MiloTailscaleBridge_nativeUpdateInterfaces
func Java_com_nexusai_app_runtime_MiloTailscaleBridge_nativeUpdateInterfaces(env *C.JNIEnv, _ C.jobject, ifJSON C.jstring) C.jboolean {
	if err := tsnetembed.UpdatePlatformNetworkInterfaces(goStringFromJString(env, ifJSON)); err != nil {
		return C.JNI_FALSE
	}
	return C.JNI_TRUE
}

func main() {}
