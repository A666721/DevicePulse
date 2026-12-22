package com.devpulse.monitor;

import android.os.RemoteException;

import com.devpulse.monitor.data.FrameStatsSampler;
import com.devpulse.monitor.data.PrivilegedProbe;
import com.devpulse.monitor.data.TracefsGpuSampler;

/**
 * 由 Shizuku 以 Shell (uid 2000) 或 Root (uid 0) 身份启动的 UserService。
 * 不依赖 Android 应用 Context，只使用普通文件 IO 读取 /proc 与 sysfs。
 */
public class PrivilegedReaderService extends IPrivilegedReader.Stub {

    /** Shizuku 反射创建服务实例时使用的无参构造器。 */
    public PrivilegedReaderService() {
    }

    @Override
    public void destroy() {
        try {
            TracefsGpuSampler.stop();
        } catch (Throwable ignored) {
        }
        try {
            FrameStatsSampler.stop();
        } catch (Throwable ignored) {
        }
        try {
            System.exit(0);
        } catch (Throwable ignored) {
            // 进程退出失败也无其他可清理资源。
        }
    }

    @Override
    public String readSnapshot() throws RemoteException {
        try {
            return PrivilegedProbe.collectSnapshot();
        } catch (Throwable t) {
            try {
                return "V=1\nUID=-1\nERR=" + PrivilegedProbe.oneLine(t.toString()) + "\n@@END\n";
            } catch (Throwable ignored) {
                return "V=1\nUID=-1\n@@END\n";
            }
        }
    }
}