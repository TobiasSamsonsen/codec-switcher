// The password-authenticated key exchange used by adb pairing. Android has no public API for it.
#include <jni.h>
#include <openssl/curve25519.h>
#include <openssl/mem.h>

// adb includes the terminating zero in both names.
static const uint8_t kClient[] = "adb pair client";
static const uint8_t kServer[] = "adb pair server";

/** Writes our message to outMessage and returns a context, or 0 on failure. */
JNIEXPORT jlong JNICALL Java_app_codecswitcher_Spake2_create(
        JNIEnv *env, jobject thiz, jbyteArray password, jbyteArray outMessage) {
    (void) thiz;
    if ((*env)->GetArrayLength(env, outMessage) != SPAKE2_MAX_MSG_SIZE) return 0;
    SPAKE2_CTX *ctx = SPAKE2_CTX_new(spake2_role_alice, kClient, sizeof(kClient), kServer, sizeof(kServer));
    if (ctx == NULL) return 0;

    jsize length = (*env)->GetArrayLength(env, password);
    jbyte *bytes = (*env)->GetByteArrayElements(env, password, NULL);
    uint8_t message[SPAKE2_MAX_MSG_SIZE];
    size_t written = 0;
    int ok = bytes != NULL &&
             SPAKE2_generate_msg(ctx, message, &written, sizeof(message), (const uint8_t *) bytes, (size_t) length);
    if (bytes != NULL) (*env)->ReleaseByteArrayElements(env, password, bytes, JNI_ABORT);
    if (!ok || written != sizeof(message)) {
        SPAKE2_CTX_free(ctx);
        return 0;
    }
    (*env)->SetByteArrayRegion(env, outMessage, 0, sizeof(message), (const jbyte *) message);
    return (jlong) (intptr_t) ctx;
}

/** Returns the shared key material, or null if the peer's message is invalid. */
JNIEXPORT jbyteArray JNICALL Java_app_codecswitcher_Spake2_process(
        JNIEnv *env, jobject thiz, jlong handle, jbyteArray peerMessage) {
    (void) thiz;
    uint8_t message[SPAKE2_MAX_MSG_SIZE];
    if ((*env)->GetArrayLength(env, peerMessage) != (jsize) sizeof(message)) return NULL;
    (*env)->GetByteArrayRegion(env, peerMessage, 0, sizeof(message), (jbyte *) message);

    uint8_t key[SPAKE2_MAX_KEY_SIZE];
    size_t written = 0;
    if (!SPAKE2_process_msg((SPAKE2_CTX *) (intptr_t) handle, key, &written, sizeof(key), message, sizeof(message))) {
        return NULL;
    }
    jbyteArray result = (*env)->NewByteArray(env, (jsize) written);
    if (result != NULL) (*env)->SetByteArrayRegion(env, result, 0, (jsize) written, (const jbyte *) key);
    OPENSSL_cleanse(key, sizeof(key));
    return result;
}

JNIEXPORT void JNICALL Java_app_codecswitcher_Spake2_free(JNIEnv *env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    SPAKE2_CTX_free((SPAKE2_CTX *) (intptr_t) handle);
}
