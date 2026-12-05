package com.bd7msl.mmdvmphone;

/** pty 虚拟串口的 JNI 封装，具体实现在 jni/ptymux.c */
public final class PtyMux {

    static {
        System.loadLibrary("ptymux");
    }

    private PtyMux() { }

    /** 打开一对 pty 主/从设备，返回主设备 fd，失败返回 -1 */
    public static native int openMaster();

    /** 从设备路径，例如 /dev/pts/3，交给 MMDVMHost 当串口用 */
    public static native String slaveName();

    /** 最近一次打开失败的原因 */
    public static native String lastError();

    /** 读主设备；>0 字节数，0 对端关闭，-1 致命错误，-2 可重试 */
    public static native int readMaster(int fd, byte[] buf);

    /** 写主设备 */
    public static native int writeMaster(int fd, byte[] buf, int off, int len);

    public static native void closeMaster();

    public static native void setNonBlocking(int fd, boolean on);
}