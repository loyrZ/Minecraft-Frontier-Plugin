import java.lang.classfile.*;
import java.lang.constant.*;
import java.nio.file.*;
import java.util.Set;

/** Usage: java MagicPatcher <path to ExecutionEvents.class> */
public class MagicPatcher {
  static final ClassDesc GATE = ClassDesc.of("dev.korrapack.magicgate.WandGate");
  static final Set<String> METHODS = Set.of("onInteract", "onShift", "onEnClick");

  public static void main(String[] a) throws Exception {
    Path p = Path.of(a[0]);
    ClassFile cf = ClassFile.of(ClassFile.StackMapsOption.GENERATE_STACK_MAPS,
        ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.defaultResolver()));
    ClassModel cm = cf.parse(Files.readAllBytes(p));
    int[] count = {0};
    byte[] out = cf.transformClass(cm, (cb, ce) -> {
      if (ce instanceof MethodModel mm && METHODS.contains(mm.methodName().stringValue())) {
        MethodTypeDesc type = mm.methodTypeSymbol();
        boolean isStatic = (mm.flags().flagsMask() & ClassFile.ACC_STATIC) != 0;
        if (type.parameterCount() >= 1) {
          int slot = isStatic ? 0 : 1;
          ClassDesc ret = type.returnType();
          count[0]++;
          cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
            public void atStart(CodeBuilder b) {
              Label ok = b.newLabel();
              b.aload(slot);
              b.invokestatic(GATE, "blocked", MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object));
              b.ifeq(ok);
              if (ret.equals(ConstantDescs.CD_void)) {
                b.return_();
              } else if (ret.isPrimitive()) {
                b.iconst_0();
                b.ireturn();
              } else {
                b.aconst_null();
                b.areturn();
              }
              b.labelBinding(ok);
            }

            public void accept(CodeBuilder b, CodeElement e) {
              b.with(e);
            }
          }));
          return;
        }
      }
      cb.with(ce);
    });
    Files.write(p, out);
    System.out.println("patched " + count[0] + " methods");
  }
}
