package rcagent;
import java.lang.classfile.*; import java.lang.constant.*; import java.lang.instrument.*; import java.security.ProtectionDomain; import java.util.jar.JarFile;
public final class Agent {
    public static void premain(String a, Instrumentation in) throws Exception {
        in.appendToBootstrapClassLoaderSearch(new JarFile(a));
        in.addTransformer(new ClassFileTransformer() {
            @Override public byte[] transform(ClassLoader l, String n, Class<?> c, ProtectionDomain d, byte[] b) {
                boolean mc = "net/minecraft/client/Minecraft".equals(n), win = "com/mojang/blaze3d/platform/Window".equals(n);
                if (!mc && (!win || Boolean.getBoolean("rc.show"))) return null;
                try { var cf = ClassFile.of(ClassFile.ConstantPoolSharingOption.SHARED_POOL);
                    return cf.transformClass(cf.parse(b), ClassTransform.transformingMethodBodies(m -> mc ? m.methodName().equalsString("runTick") : m.methodName().equalsString("show"), new CodeTransform() {
                        @Override public void atStart(CodeBuilder cb) { if (mc) cb.aload(0).invokestatic(ClassDesc.of("rc.Hook"), "frame", MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object)); else cb.return_(); }
                        @Override public void accept(CodeBuilder cb, CodeElement e) { if (mc) cb.with(e); }
                    }));
                } catch (Throwable t) { t.printStackTrace(); Runtime.getRuntime().halt(9); return null; }
            }
        });
    }
}
