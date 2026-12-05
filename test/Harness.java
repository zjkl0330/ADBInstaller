import com.dsh.installer.AdbClient;
import com.dsh.installer.Shim;
import java.io.File;

public class Harness {
    static void init() throws Exception {
        java.lang.reflect.Field f = Shim.class.getField("app");
        Shim s = new Shim();
        f.set(null, s);
    }
    public static void main(String[] a) throws Exception {
        init();
        File keys = new File("/tmp/dshkeys");
        Shim.Conn c = Shim.connectPort(15555, 6000);
        System.out.println("[t] connect: " + c.ok + " " + c.msg);
        // 300KB 假 apk
        File tmp = new File("/tmp/fake.apk");
        byte[] blob = new byte[300*1024];
        for (int i=0;i<blob.length;i++) blob[i]=(byte)(i*31);
        java.io.FileOutputStream fo=new java.io.FileOutputStream(tmp);
        fo.write(blob); fo.close();
        Shim.Result r = Shim.install(tmp.getAbsolutePath());
        System.out.println("[t] install ok=" + r.ok);
        System.out.println("[t] trace:\n" + r.raw);
        if (r.hint != null) System.out.println("[t] hint: " + r.hint);
        Shim.Result u = Shim.uninstall("com.example.x");
        System.out.println("[t] uninstall ok=" + u.ok + " raw=" + u.raw.trim());
    }
}
