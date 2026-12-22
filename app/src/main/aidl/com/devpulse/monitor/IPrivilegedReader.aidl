package com.devpulse.monitor;

/**
 * Shizuku UserService 接口：以 Shell / Root 身份读取系统受保护的采样节点。
 * 服务运行在 Shizuku 启动的独立进程中，应用主进程只通过 Binder 获取纯文本快照。
 */
interface IPrivilegedReader {

    /** Shizuku 保留的销毁方法（调用后退出 UserService 进程）。 */
    void destroy() = 16777114;

    /** 返回一次合并采集的原始快照文本；任何节点不可读时对应区段为空。 */
    String readSnapshot() = 1;

}