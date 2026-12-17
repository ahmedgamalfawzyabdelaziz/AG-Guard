package hev.htproxy

/**
 * JNI binding for hev-socks5-tunnel (MIT, https://github.com/heiher/hev-socks5-tunnel).
 *
 * The native library registers these methods in JNI_OnLoad against the class
 * name `hev/htproxy/TProxyService` (upstream defaults PKGNAME=hev/htproxy,
 * CLSNAME=TProxyService), so this class must keep exactly this package and
 * name. It is kept un-obfuscated by proguard-rules.pro.
 *
 * [TProxyStartService] spawns the native tunnel thread reading packets from
 * the TUN file descriptor and forwarding them to the SOCKS5 server named in
 * the YAML config at [configPath]. [TProxyStopService] blocks until the
 * native thread has exited.
 */
class TProxyService {

    external fun TProxyStartService(configPath: String, fd: Int)

    external fun TProxyStopService()

    /** [txPackets, txBytes, rxPackets, rxBytes] */
    external fun TProxyGetStats(): LongArray?

    companion object {
        init {
            System.loadLibrary("hev-socks5-tunnel")
        }
    }
}
