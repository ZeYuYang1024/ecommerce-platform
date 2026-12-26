package com.ecommerce.order.architecture;

import org.springframework.asm.AnnotationVisitor;
import org.springframework.asm.ClassReader;
import org.springframework.asm.ClassVisitor;
import org.springframework.asm.FieldVisitor;
import org.springframework.asm.Label;
import org.springframework.asm.MethodVisitor;
import org.springframework.asm.Opcodes;
import org.springframework.asm.RecordComponentVisitor;
import org.springframework.asm.Type;
import org.springframework.asm.TypePath;

import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Reads symbolic bytecode references without treating string literals as dependencies. */
final class ClassDependencies extends ClassVisitor {
    private static final Pattern SIGNATURE_TYPE = Pattern.compile("L([\\w$/]+)(?=[;<.])");
    private final Set<String> types = new TreeSet<>();

    private ClassDependencies() {
        super(Opcodes.ASM9);
    }

    static Set<String> read(byte[] bytecode) {
        var reader = new ClassReader(bytecode);
        var scan = new ClassDependencies();
        var buffer = new char[reader.getMaxStringLength()];
        for (int index = 1; index < reader.getItemCount(); index++) {
            int offset = reader.getItem(index);
            if (offset == 0) continue; // The reserved slot after a long/double.
            switch (reader.readByte(offset - 1)) {
                case 7 -> scan.className(reader.readUTF8(offset, buffer)); // CONSTANT_Class
                case 12 -> scan.descriptor(reader.readUTF8(offset + 2, buffer)); // NameAndType
                case 16 -> scan.descriptor(reader.readUTF8(offset, buffer)); // MethodType
                default -> {}
            }
        }
        reader.accept(scan, ClassReader.SKIP_FRAMES);
        scan.types.remove(reader.getClassName());
        return scan.types;
    }

    private void className(String name) {
        if (name.startsWith("[")) {
            descriptor(name);
        } else {
            types.add(name);
        }
    }

    private void descriptor(String descriptor) {
        addType(Type.getType(descriptor));
    }

    private void addType(Type type) {
        switch (type.getSort()) {
            case Type.ARRAY -> addType(type.getElementType());
            case Type.OBJECT -> types.add(type.getInternalName());
            case Type.METHOD -> {
                addType(type.getReturnType());
                for (var argument : type.getArgumentTypes()) addType(argument);
            }
            default -> {}
        }
    }

    private void signature(String signature) {
        if (signature == null) return;
        // An inner-class suffix shares the declaring package. Normal class constants also carry its
        // full binary name.
        var names = SIGNATURE_TYPE.matcher(signature);
        while (names.find()) {
            String name = names.group(1);
            if (name.contains("/")) types.add(name);
        }
    }

    @Override
    public void visit(
            int version,
            int access,
            String name,
            String signature,
            String parent,
            String[] interfaces) {
        signature(signature);
    }

    @Override
    public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
        descriptor(descriptor);
        return annotationValues();
    }

    @Override
    public AnnotationVisitor visitTypeAnnotation(
            int ref, TypePath path, String descriptor, boolean visible) {
        return visitAnnotation(descriptor, visible);
    }

    private AnnotationVisitor annotationValues() {
        return new AnnotationVisitor(Opcodes.ASM9) {
            @Override
            public void visit(String name, Object value) {
                if (value instanceof Type type) addType(type);
            }

            @Override
            public void visitEnum(String name, String descriptor, String value) {
                descriptor(descriptor);
            }

            @Override
            public AnnotationVisitor visitAnnotation(String name, String descriptor) {
                return ClassDependencies.this.visitAnnotation(descriptor, false);
            }

            @Override
            public AnnotationVisitor visitArray(String name) {
                return this;
            }
        };
    }

    @Override
    public FieldVisitor visitField(
            int access, String name, String descriptor, String signature, Object value) {
        descriptor(descriptor);
        signature(signature);
        return new FieldVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                return ClassDependencies.this.visitAnnotation(descriptor, visible);
            }

            @Override
            public AnnotationVisitor visitTypeAnnotation(
                    int ref, TypePath path, String descriptor, boolean visible) {
                return visitAnnotation(descriptor, visible);
            }
        };
    }

    @Override
    public RecordComponentVisitor visitRecordComponent(
            String name, String descriptor, String signature) {
        descriptor(descriptor);
        signature(signature);
        return new RecordComponentVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                return ClassDependencies.this.visitAnnotation(descriptor, visible);
            }

            @Override
            public AnnotationVisitor visitTypeAnnotation(
                    int ref, TypePath path, String descriptor, boolean visible) {
                return visitAnnotation(descriptor, visible);
            }
        };
    }

    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        descriptor(descriptor);
        signature(signature);
        return new MethodVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotationDefault() {
                return annotationValues();
            }

            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                return ClassDependencies.this.visitAnnotation(descriptor, visible);
            }

            @Override
            public AnnotationVisitor visitParameterAnnotation(
                    int index, String descriptor, boolean visible) {
                return visitAnnotation(descriptor, visible);
            }

            @Override
            public AnnotationVisitor visitTypeAnnotation(
                    int ref, TypePath path, String descriptor, boolean visible) {
                return visitAnnotation(descriptor, visible);
            }

            @Override
            public AnnotationVisitor visitInsnAnnotation(
                    int ref, TypePath path, String descriptor, boolean visible) {
                return visitAnnotation(descriptor, visible);
            }

            @Override
            public AnnotationVisitor visitTryCatchAnnotation(
                    int ref, TypePath path, String descriptor, boolean visible) {
                return visitAnnotation(descriptor, visible);
            }

            @Override
            public AnnotationVisitor visitLocalVariableAnnotation(
                    int ref,
                    TypePath path,
                    Label[] start,
                    Label[] end,
                    int[] slots,
                    String descriptor,
                    boolean visible) {
                return visitAnnotation(descriptor, visible);
            }

            @Override
            public void visitLocalVariable(
                    String name,
                    String descriptor,
                    String signature,
                    Label start,
                    Label end,
                    int slot) {
                descriptor(descriptor);
                signature(signature);
            }
        };
    }
}
