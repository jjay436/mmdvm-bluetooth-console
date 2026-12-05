/*
 * ptymux.c —— 为 MMDVMHost 提供虚拟串口（pty）并做读写桥接
 * 只做三件事：开一对 pty、返回从设备路径、在主设备 fd 上收发字节。
 */
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <pty.h>
#include <termios.h>

static int  g_master = -1;
static char g_slave[64] = {0};
static char g_err[128] = {0};

JNIEXPORT jint JNICALL
Java_com_bd7msl_mmdvmphone_PtyMux_openMaster(JNIEnv *env, jclass clazz)
{
    (void)env; (void)clazz;
    if (g_master >= 0) {
        close(g_master);
        g_master = -1;
    }

    int master = posix_openpt(O_RDWR | O_NOCTTY);
    if (master < 0) {
        snprintf(g_err, sizeof(g_err), "posix_openpt: %d", errno);
        return -1;
    }
    if (grantpt(master) != 0) {
        snprintf(g_err, sizeof(g_err), "grantpt: %d", errno);
        close(master);
        return -1;
    }
    if (unlockpt(master) != 0) {
        snprintf(g_err, sizeof(g_err), "unlockpt: %d", errno);
        close(master);
        return -1;
    }
    const char *name = ptsname(master);
    if (name == NULL) {
        snprintf(g_err, sizeof(g_err), "ptsname: %d", errno);
        close(master);
        return -1;
    }
    strncpy(g_slave, name, sizeof(g_slave) - 1);
    g_slave[sizeof(g_slave) - 1] = 0;
    g_master = master;
    return master;
}

JNIEXPORT jstring JNICALL
Java_com_bd7msl_mmdvmphone_PtyMux_slaveName(JNIEnv *env, jclass clazz)
{
    (void)clazz;
    return (*env)->NewStringUTF(env, g_slave);
}

JNIEXPORT jstring JNICALL
Java_com_bd7msl_mmdvmphone_PtyMux_lastError(JNIEnv *env, jclass clazz)
{
    (void)clazz;
    return (*env)->NewStringUTF(env, g_err);
}

/* 返回值：>0 读到的字节数；0 = 对端已关闭；-1 = 致命错误；-2 = 可重试 */
JNIEXPORT jint JNICALL
Java_com_bd7msl_mmdvmphone_PtyMux_readMaster(JNIEnv *env, jclass clazz, jint fd, jbyteArray buf)
{
    (void)clazz;
    if (fd < 0) return -1;

    jsize cap = (*env)->GetArrayLength(env, buf);
    jbyte *p = (*env)->GetByteArrayElements(env, buf, NULL);
    if (p == NULL) return -1;

    ssize_t n = read((int)fd, p, (size_t)cap);
    int err = errno;
    (*env)->ReleaseByteArrayElements(env, buf, p, 0);

    if (n > 0) return (jint)n;
    if (n == 0) return 0;
    if (err == EINTR || err == EAGAIN) return -2;
    return -1;
}

JNIEXPORT jint JNICALL
Java_com_bd7msl_mmdvmphone_PtyMux_writeMaster(JNIEnv *env, jclass clazz, jint fd, jbyteArray buf, jint off, jint len)
{
    (void)clazz;
    if (fd < 0 || len <= 0) return -1;

    jbyte *p = (*env)->GetByteArrayElements(env, buf, NULL);
    if (p == NULL) return -1;
    ssize_t n = write((int)fd, p + off, (size_t)len);
    int err = errno;
    (*env)->ReleaseByteArrayElements(env, buf, p, JNI_ABORT);

    if (n > 0) return (jint)n;
    if (err == EINTR || err == EAGAIN) return -2;
    return -1;
}

JNIEXPORT void JNICALL
Java_com_bd7msl_mmdvmphone_PtyMux_closeMaster(JNIEnv *env, jclass clazz)
{
    (void)env; (void)clazz;
    if (g_master >= 0) {
        close(g_master);
        g_master = -1;
    }
}

/* 让主设备上的 read 可以被别的线程打断：把 fd 设成非阻塞 */
JNIEXPORT void JNICALL
Java_com_bd7msl_mmdvmphone_PtyMux_setNonBlocking(JNIEnv *env, jclass clazz, jint fd, jboolean on)
{
    (void)env; (void)clazz;
    if (fd < 0) return;
    int flags = fcntl((int)fd, F_GETFL, 0);
    if (flags < 0) return;
    if (on) flags |= O_NONBLOCK; else flags &= ~O_NONBLOCK;
    fcntl((int)fd, F_SETFL, flags);
}