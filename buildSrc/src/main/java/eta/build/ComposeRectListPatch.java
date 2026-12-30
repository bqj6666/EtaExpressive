package eta.build;

import org.gradle.api.GradleException;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.util.*;

/**
 * 回移 AndroidX Compose UI 1.13.0-rc01（Icec9e / b/549552303）修复到 1.13.0-alpha01：
 * 当祖先在测量阶段查询对齐线（如 Material 3 InteractiveListItemMeasurePolicy、Row baseline）时，
 * MeasurePassDelegate.calculateAlignmentLines 会触发 layoutChildren()：
 * 1) NodeCoordinator.placeSelf-MLgxB_4 在 isPlacingForAlignment 为 true 时跳过 recalculateRectIfDirty。
 * 2) AlignmentLines.recalculate$lambda$0 在父节点处于 isPlacingForAlignment 时向子节点传播该标记，
 *    并在调用 layoutChildren() 后（含异常路径）恢复原值。
 * 3) MeasurePassDelegate.layoutChildrenBlock$lambda$0 在 placeChildren() 前保存各子节点原有的
 *    isPlacingForAlignment 状态，传播父节点当前状态，并在结束后（含异常路径）逐个恢复，
 *    避免嵌套 layoutChildren() 相互覆盖标记。
 *
 * 使用 private static synthetic 辅助方法避免修改 AlignmentLinesOwner 接口签名与新增独立类文件。
 */
final class ComposeRectListPatch implements Opcodes {
    static final String COORD = "androidx/compose/ui/node/NodeCoordinator";
    static final String ALIGNMENT_LINES = "androidx/compose/ui/node/AlignmentLines";
    static final String MEASURE_PASS = "androidx/compose/ui/node/MeasurePassDelegate";

    private static final String LOOKAHEAD_PASS = "androidx/compose/ui/node/LookaheadPassDelegate";
    private static final String ALIGNMENT_OWNER = "androidx/compose/ui/node/AlignmentLinesOwner";
    private static final String LOOKAHEAD_DELEGATE = "androidx/compose/ui/node/LookaheadDelegate";
    private static final String LAYOUT_NODE = "androidx/compose/ui/node/LayoutNode";
    private static final String RECT_MANAGER = "androidx/compose/ui/spatial/RectManager";
    private static final String MEASURE_RESULT = "androidx/compose/ui/layout/MeasureResult";
    private static final String MUTABLE_OBJECT_LIST = "androidx/collection/MutableObjectList";

    private static final String HELPER_IS_PLACING = "eta$isPlacingForAlignment";
    private static final String HELPER_SET_PLACING = "eta$setPlacingForAlignment";
    private static final String HELPER_LAYOUT_CHILD = "eta$layoutChildrenForAlignment";
    private static final String HELPER_PLACE_CHILDREN = "eta$placeChildrenPreservingAlignment";

    private static final String DESC_OWNER_BOOL = "(L" + ALIGNMENT_OWNER + ";)Z";
    private static final String DESC_OWNER_SET_BOOL = "(L" + ALIGNMENT_OWNER + ";Z)V";
    private static final String DESC_LAYOUT_CHILD = "(L" + ALIGNMENT_LINES + ";L" + ALIGNMENT_OWNER + ";)V";
    private static final String DESC_PLACE_CHILDREN = "(L" + MEASURE_PASS + ";)V";

    static byte[] patch(byte[] input, String name) {
        ClassNode c = new ClassNode(ASM9);
        new ClassReader(input).accept(c, 0);
        if (name.equals(COORD)) {
            patchNodeCoordinator(c);
        } else if (name.equals(ALIGNMENT_LINES)) {
            patchAlignmentLines(c);
        } else if (name.equals(MEASURE_PASS)) {
            patchMeasurePassDelegate(c);
        } else {
            throw new GradleException("Unexpected RectList patch target: " + name);
        }
        // 使用 COMPUTE_MAXS + 显式 StackMapTable 帧，避免 buildSrc 转换阶段缺少 Android/Kotlin 类无法 COMPUTE_FRAMES。
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        c.accept(w);
        return w.toByteArray();
    }

    /** 在 NodeCoordinator.placeSelf-MLgxB_4 调用 recalculateRectIfDirty 前补上 !isPlacingForAlignment$ui() 守卫。 */
    private static void patchNodeCoordinator(ClassNode c) {
        MethodNode m = singleMethod(c, "placeSelf-MLgxB_4");
        int patched = 0;
        for (AbstractInsnNode insn : m.instructions.toArray()) {
            if (!(insn instanceof MethodInsnNode call)
                    || !call.owner.equals(RECT_MANAGER)
                    || !call.name.equals("recalculateRectIfDirty")
                    || !call.desc.equals("(L" + LAYOUT_NODE + ";)V")) {
                continue;
            }
            // 向前定位紧邻的 if_acmpne（判断 this == layoutNode.getOuterCoordinator$ui()）
            JumpInsnNode cmpJump = null;
            for (AbstractInsnNode prev = call.getPrevious(); prev != null; prev = prev.getPrevious()) {
                if (prev.getOpcode() == IF_ACMPEQ || prev.getOpcode() == IF_ACMPNE) {
                    cmpJump = (JumpInsnNode) prev;
                    break;
                }
            }
            require(cmpJump != null && cmpJump.getOpcode() == IF_ACMPNE, "placeSelf outerCoordinator guard");
            InsnList guard = new InsnList();
            guard.add(new VarInsnNode(ALOAD, 0));
            guard.add(new MethodInsnNode(INVOKEVIRTUAL, COORD, "isPlacingForAlignment$ui", "()Z", false));
            guard.add(new JumpInsnNode(IFNE, cmpJump.label));
            m.instructions.insert(cmpJump, guard);
            patched++;
        }
        require(patched == 1, "placeSelf recalculateRectIfDirty count=" + patched);
    }

    /** 在 AlignmentLines.recalculate$lambda$0 中，向脏子节点传播并恢复 isPlacingForAlignment。 */
    private static void patchAlignmentLines(ClassNode c) {
        MethodNode m = singleMethod(c, "recalculate$lambda$0");
        int replaced = 0;
        for (AbstractInsnNode insn : m.instructions.toArray()) {
            if (!(insn instanceof MethodInsnNode call)
                    || !call.owner.equals(ALIGNMENT_OWNER)
                    || !call.name.equals("layoutChildren")
                    || !call.desc.equals("()V")) {
                continue;
            }
            AbstractInsnNode prev = call.getPrevious();
            require(prev instanceof VarInsnNode v && v.getOpcode() == ALOAD && v.var == 1,
                    "recalculate$lambda$0 owner load");
            m.instructions.insertBefore(prev, new VarInsnNode(ALOAD, 0));
            m.instructions.set(call, new MethodInsnNode(INVOKESTATIC, ALIGNMENT_LINES, HELPER_LAYOUT_CHILD, DESC_LAYOUT_CHILD, false));
            replaced++;
        }
        require(replaced == 1, "recalculate$lambda$0 layoutChildren count=" + replaced);
        c.methods.add(emitIsPlacingForAlignment());
        c.methods.add(emitSetPlacingForAlignment());
        c.methods.add(emitLayoutChildrenForAlignment());
    }

    /** 在 MeasurePassDelegate.layoutChildrenBlock$lambda$0 中保存并恢复所有子节点的 isPlacingForAlignment。 */
    private static void patchMeasurePassDelegate(ClassNode c) {
        MethodNode m = singleMethod(c, "layoutChildrenBlock$lambda$0");
        AbstractInsnNode[] insns = m.instructions.toArray();
        int firstForEach = -1;
        int checkOrder = -1;
        for (int i = 0; i < insns.length; i++) {
            if (insns[i] instanceof MethodInsnNode call) {
                if (firstForEach == -1
                        && call.owner.equals(MEASURE_PASS)
                        && call.name.equals("forEachChildAlignmentLinesOwner")) {
                    firstForEach = i;
                } else if (checkOrder == -1
                        && call.owner.equals(MEASURE_PASS)
                        && call.name.equals("checkChildrenPlaceOrderForUpdates")
                        && call.desc.equals("()V")) {
                    checkOrder = i;
                }
            }
        }
        require(firstForEach >= 0 && checkOrder > firstForEach + 2, "layoutChildrenBlock$lambda$0 markers");
        AbstractInsnNode endLoad = insns[checkOrder - 1];
        require(endLoad instanceof VarInsnNode v && v.getOpcode() == ALOAD && v.var == 0,
                "layoutChildrenBlock$lambda$0 checkOrder receiver");
        require(m.tryCatchBlocks == null || m.tryCatchBlocks.isEmpty(),
                "layoutChildrenBlock$lambda$0 unexpected try-catch");

        Set<LabelNode> removedLabels = new HashSet<>();
        AbstractInsnNode cursor = insns[firstForEach].getNext();
        while (cursor != null && cursor != endLoad) {
            AbstractInsnNode next = cursor.getNext();
            if (cursor instanceof LabelNode label) {
                removedLabels.add(label);
            }
            m.instructions.remove(cursor);
            cursor = next;
        }
        if (m.localVariables != null) {
            m.localVariables.removeIf(lv -> removedLabels.contains(lv.start) || removedLabels.contains(lv.end));
        }

        InsnList call = new InsnList();
        call.add(new VarInsnNode(ALOAD, 0));
        call.add(new MethodInsnNode(INVOKESTATIC, MEASURE_PASS, HELPER_PLACE_CHILDREN, DESC_PLACE_CHILDREN, false));
        m.instructions.insertBefore(endLoad, call);
        c.methods.add(emitPlaceChildrenPreservingAlignment());
    }

    private static MethodNode emitIsPlacingForAlignment() {
        MethodNode m = new MethodNode(ASM9, ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC,
                HELPER_IS_PLACING, DESC_OWNER_BOOL, null, null);
        Label notLookahead = new Label();
        Label retFalse = new Label();
        m.visitCode();
        m.visitVarInsn(ALOAD, 0);
        m.visitTypeInsn(INSTANCEOF, LOOKAHEAD_PASS);
        m.visitJumpInsn(IFEQ, notLookahead);
        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(INVOKEINTERFACE, ALIGNMENT_OWNER, "getInnerCoordinator", "()L" + COORD + ";", true);
        m.visitMethodInsn(INVOKEVIRTUAL, COORD, "getLookaheadDelegate", "()L" + LOOKAHEAD_DELEGATE + ";", false);
        m.visitVarInsn(ASTORE, 1);
        m.visitVarInsn(ALOAD, 1);
        m.visitJumpInsn(IFNULL, retFalse);
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKEVIRTUAL, LOOKAHEAD_DELEGATE, "isPlacingForAlignment$ui", "()Z", false);
        m.visitInsn(IRETURN);
        m.visitLabel(retFalse);
        m.visitFrame(F_APPEND, 1, new Object[]{LOOKAHEAD_DELEGATE}, 0, null);
        m.visitInsn(ICONST_0);
        m.visitInsn(IRETURN);
        m.visitLabel(notLookahead);
        m.visitFrame(F_CHOP, 1, null, 0, null);
        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(INVOKEINTERFACE, ALIGNMENT_OWNER, "getInnerCoordinator", "()L" + COORD + ";", true);
        m.visitMethodInsn(INVOKEVIRTUAL, COORD, "isPlacingForAlignment$ui", "()Z", false);
        m.visitInsn(IRETURN);
        m.visitMaxs(1, 2);
        m.visitEnd();
        return m;
    }

    private static MethodNode emitSetPlacingForAlignment() {
        MethodNode m = new MethodNode(ASM9, ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC,
                HELPER_SET_PLACING, DESC_OWNER_SET_BOOL, null, null);
        Label notLookahead = new Label();
        Label done = new Label();
        m.visitCode();
        m.visitVarInsn(ALOAD, 0);
        m.visitTypeInsn(INSTANCEOF, LOOKAHEAD_PASS);
        m.visitJumpInsn(IFEQ, notLookahead);
        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(INVOKEINTERFACE, ALIGNMENT_OWNER, "getInnerCoordinator", "()L" + COORD + ";", true);
        m.visitMethodInsn(INVOKEVIRTUAL, COORD, "getLookaheadDelegate", "()L" + LOOKAHEAD_DELEGATE + ";", false);
        m.visitVarInsn(ASTORE, 2);
        m.visitVarInsn(ALOAD, 2);
        m.visitJumpInsn(IFNULL, done);
        m.visitVarInsn(ALOAD, 2);
        m.visitVarInsn(ILOAD, 1);
        m.visitMethodInsn(INVOKEVIRTUAL, LOOKAHEAD_DELEGATE, "setPlacingForAlignment$ui", "(Z)V", false);
        m.visitLabel(done);
        m.visitFrame(F_APPEND, 1, new Object[]{LOOKAHEAD_DELEGATE}, 0, null);
        m.visitInsn(RETURN);
        m.visitLabel(notLookahead);
        m.visitFrame(F_CHOP, 1, null, 0, null);
        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(INVOKEINTERFACE, ALIGNMENT_OWNER, "getInnerCoordinator", "()L" + COORD + ";", true);
        m.visitVarInsn(ILOAD, 1);
        m.visitMethodInsn(INVOKEVIRTUAL, COORD, "setPlacingForAlignment$ui", "(Z)V", false);
        m.visitInsn(RETURN);
        m.visitMaxs(2, 3);
        m.visitEnd();
        return m;
    }

    private static MethodNode emitLayoutChildrenForAlignment() {
        MethodNode m = new MethodNode(ASM9, ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC,
                HELPER_LAYOUT_CHILD, DESC_LAYOUT_CHILD, null, null);
        Label direct = new Label();
        Label tryStart = new Label();
        Label tryEnd = new Label();
        Label catchAll = new Label();
        m.visitCode();
        m.visitVarInsn(ALOAD, 0);
        m.visitFieldInsn(GETFIELD, ALIGNMENT_LINES, "alignmentLinesOwner", "L" + ALIGNMENT_OWNER + ";");
        m.visitMethodInsn(INVOKESTATIC, ALIGNMENT_LINES, HELPER_IS_PLACING, DESC_OWNER_BOOL, false);
        m.visitJumpInsn(IFEQ, direct);

        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKESTATIC, ALIGNMENT_LINES, HELPER_IS_PLACING, DESC_OWNER_BOOL, false);
        m.visitVarInsn(ISTORE, 2);
        m.visitVarInsn(ALOAD, 1);
        m.visitInsn(ICONST_1);
        m.visitMethodInsn(INVOKESTATIC, ALIGNMENT_LINES, HELPER_SET_PLACING, DESC_OWNER_SET_BOOL, false);

        m.visitLabel(tryStart);
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKEINTERFACE, ALIGNMENT_OWNER, "layoutChildren", "()V", true);
        m.visitLabel(tryEnd);
        m.visitVarInsn(ALOAD, 1);
        m.visitVarInsn(ILOAD, 2);
        m.visitMethodInsn(INVOKESTATIC, ALIGNMENT_LINES, HELPER_SET_PLACING, DESC_OWNER_SET_BOOL, false);
        m.visitInsn(RETURN);

        m.visitLabel(catchAll);
        m.visitFrame(F_FULL, 3, new Object[]{ALIGNMENT_LINES, ALIGNMENT_OWNER, INTEGER}, 1, new Object[]{"java/lang/Throwable"});
        m.visitVarInsn(ASTORE, 3);
        m.visitVarInsn(ALOAD, 1);
        m.visitVarInsn(ILOAD, 2);
        m.visitMethodInsn(INVOKESTATIC, ALIGNMENT_LINES, HELPER_SET_PLACING, DESC_OWNER_SET_BOOL, false);
        m.visitVarInsn(ALOAD, 3);
        m.visitInsn(ATHROW);

        m.visitLabel(direct);
        m.visitFrame(F_CHOP, 1, null, 0, null);
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKEINTERFACE, ALIGNMENT_OWNER, "layoutChildren", "()V", true);
        m.visitInsn(RETURN);

        m.visitTryCatchBlock(tryStart, tryEnd, catchAll, null);
        m.visitMaxs(2, 4);
        m.visitEnd();
        return m;
    }

    /**
     * 槽位分布：
     * 0: self (MeasurePassDelegate)
     * 1: inner (NodeCoordinator)
     * 2: placing (boolean)
     * 3: saved (MutableObjectList)
     * 4: children (List)
     * 5: size (int)
     * 6: i (int)
     * 7: child (LayoutNode)
     * 8: outer (NodeCoordinator) / thrown (Throwable)
     */
    private static MethodNode emitPlaceChildrenPreservingAlignment() {
        MethodNode m = new MethodNode(ASM9, ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC,
                HELPER_PLACE_CHILDREN, DESC_PLACE_CHILDREN, null, null);
        Label saveLoop = new Label();
        Label saveDone = new Label();
        Label hasSaved = new Label();
        Label saveNext = new Label();
        Label tryStart = new Label();
        Label tryEnd = new Label();
        Label catchAll = new Label();
        Label restoreLoop = new Label();
        Label restoreDone = new Label();
        Label restoreFalse = new Label();
        Label restoreApply = new Label();
        Label catchLoop = new Label();
        Label catchDone = new Label();
        Label catchFalse = new Label();
        Label catchApply = new Label();

        m.visitCode();
        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(INVOKEVIRTUAL, MEASURE_PASS, "getInnerCoordinator", "()L" + COORD + ";", false);
        m.visitVarInsn(ASTORE, 1);
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKEVIRTUAL, COORD, "isPlacingForAlignment$ui", "()Z", false);
        m.visitVarInsn(ISTORE, 2);
        m.visitInsn(ACONST_NULL);
        m.visitVarInsn(ASTORE, 3);
        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(INVOKEVIRTUAL, MEASURE_PASS, "getLayoutNode", "()L" + LAYOUT_NODE + ";", false);
        m.visitMethodInsn(INVOKEVIRTUAL, LAYOUT_NODE, "getChildren$ui", "()Ljava/util/List;", false);
        m.visitVarInsn(ASTORE, 4);
        m.visitVarInsn(ALOAD, 4);
        m.visitMethodInsn(INVOKEINTERFACE, "java/util/List", "size", "()I", true);
        m.visitVarInsn(ISTORE, 5);
        m.visitInsn(ICONST_0);
        m.visitVarInsn(ISTORE, 6);

        m.visitLabel(saveLoop);
        m.visitFrame(F_FULL, 7, new Object[]{MEASURE_PASS, COORD, INTEGER, MUTABLE_OBJECT_LIST, "java/util/List", INTEGER, INTEGER}, 0, new Object[]{});
        m.visitVarInsn(ILOAD, 6);
        m.visitVarInsn(ILOAD, 5);
        m.visitJumpInsn(IF_ICMPGE, saveDone);
        m.visitVarInsn(ALOAD, 4);
        m.visitVarInsn(ILOAD, 6);
        m.visitMethodInsn(INVOKEINTERFACE, "java/util/List", "get", "(I)Ljava/lang/Object;", true);
        m.visitTypeInsn(CHECKCAST, LAYOUT_NODE);
        m.visitVarInsn(ASTORE, 7);
        m.visitVarInsn(ALOAD, 7);
        m.visitMethodInsn(INVOKEVIRTUAL, LAYOUT_NODE, "getOuterCoordinator$ui", "()L" + COORD + ";", false);
        m.visitVarInsn(ASTORE, 8);
        m.visitVarInsn(ALOAD, 8);
        m.visitMethodInsn(INVOKEVIRTUAL, COORD, "isPlacingForAlignment$ui", "()Z", false);
        m.visitJumpInsn(IFEQ, saveNext);
        m.visitVarInsn(ALOAD, 3);
        m.visitJumpInsn(IFNONNULL, hasSaved);
        m.visitTypeInsn(NEW, MUTABLE_OBJECT_LIST);
        m.visitInsn(DUP);
        m.visitInsn(ICONST_0);
        m.visitInsn(ICONST_1);
        m.visitInsn(ACONST_NULL);
        m.visitMethodInsn(INVOKESPECIAL, MUTABLE_OBJECT_LIST, "<init>", "(IILkotlin/jvm/internal/DefaultConstructorMarker;)V", false);
        m.visitVarInsn(ASTORE, 3);
        m.visitLabel(hasSaved);
        m.visitFrame(F_APPEND, 2, new Object[]{LAYOUT_NODE, COORD}, 0, null);
        m.visitVarInsn(ALOAD, 3);
        m.visitVarInsn(ALOAD, 7);
        m.visitMethodInsn(INVOKEVIRTUAL, MUTABLE_OBJECT_LIST, "add", "(Ljava/lang/Object;)Z", false);
        m.visitInsn(POP);
        m.visitLabel(saveNext);
        m.visitFrame(F_SAME, 0, null, 0, null);
        m.visitVarInsn(ALOAD, 8);
        m.visitVarInsn(ILOAD, 2);
        m.visitMethodInsn(INVOKEVIRTUAL, COORD, "setPlacingForAlignment$ui", "(Z)V", false);
        m.visitIincInsn(6, 1);
        m.visitJumpInsn(GOTO, saveLoop);

        m.visitLabel(saveDone);
        m.visitFrame(F_FULL, 4, new Object[]{MEASURE_PASS, COORD, INTEGER, MUTABLE_OBJECT_LIST}, 0, new Object[]{});
        m.visitLabel(tryStart);
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKEVIRTUAL, COORD, "getMeasureResult$ui", "()L" + MEASURE_RESULT + ";", false);
        m.visitMethodInsn(INVOKEINTERFACE, MEASURE_RESULT, "placeChildren", "()V", true);
        m.visitLabel(tryEnd);

        // 正常路径恢复
        emitRestoreLoop(m, restoreLoop, restoreDone, restoreFalse, restoreApply);
        m.visitInsn(RETURN);

        // 异常路径恢复后重抛
        m.visitLabel(catchAll);
        m.visitFrame(F_FULL, 4, new Object[]{MEASURE_PASS, COORD, INTEGER, MUTABLE_OBJECT_LIST}, 1, new Object[]{"java/lang/Throwable"});
        m.visitVarInsn(ASTORE, 8);
        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(INVOKEVIRTUAL, MEASURE_PASS, "getLayoutNode", "()L" + LAYOUT_NODE + ";", false);
        m.visitMethodInsn(INVOKEVIRTUAL, LAYOUT_NODE, "getChildren$ui", "()Ljava/util/List;", false);
        m.visitVarInsn(ASTORE, 4);
        m.visitVarInsn(ALOAD, 4);
        m.visitMethodInsn(INVOKEINTERFACE, "java/util/List", "size", "()I", true);
        m.visitVarInsn(ISTORE, 5);
        m.visitInsn(ICONST_0);
        m.visitVarInsn(ISTORE, 6);
        m.visitLabel(catchLoop);
        m.visitFrame(F_FULL, 9, new Object[]{MEASURE_PASS, COORD, INTEGER, MUTABLE_OBJECT_LIST, "java/util/List", INTEGER, INTEGER, TOP, "java/lang/Throwable"}, 0, new Object[]{});
        m.visitVarInsn(ILOAD, 6);
        m.visitVarInsn(ILOAD, 5);
        m.visitJumpInsn(IF_ICMPGE, catchDone);
        m.visitVarInsn(ALOAD, 4);
        m.visitVarInsn(ILOAD, 6);
        m.visitMethodInsn(INVOKEINTERFACE, "java/util/List", "get", "(I)Ljava/lang/Object;", true);
        m.visitTypeInsn(CHECKCAST, LAYOUT_NODE);
        m.visitVarInsn(ASTORE, 7);
        m.visitVarInsn(ALOAD, 7);
        m.visitMethodInsn(INVOKEVIRTUAL, LAYOUT_NODE, "getOuterCoordinator$ui", "()L" + COORD + ";", false);
        m.visitVarInsn(ALOAD, 3);
        m.visitJumpInsn(IFNULL, catchFalse);
        m.visitVarInsn(ALOAD, 3);
        m.visitVarInsn(ALOAD, 7);
        m.visitMethodInsn(INVOKEVIRTUAL, MUTABLE_OBJECT_LIST, "contains", "(Ljava/lang/Object;)Z", false);
        m.visitJumpInsn(GOTO, catchApply);
        m.visitLabel(catchFalse);
        m.visitFrame(F_FULL, 9, new Object[]{MEASURE_PASS, COORD, INTEGER, MUTABLE_OBJECT_LIST, "java/util/List", INTEGER, INTEGER, LAYOUT_NODE, "java/lang/Throwable"}, 1, new Object[]{COORD});
        m.visitInsn(ICONST_0);
        m.visitLabel(catchApply);
        m.visitFrame(F_FULL, 9, new Object[]{MEASURE_PASS, COORD, INTEGER, MUTABLE_OBJECT_LIST, "java/util/List", INTEGER, INTEGER, LAYOUT_NODE, "java/lang/Throwable"}, 2, new Object[]{COORD, INTEGER});
        m.visitMethodInsn(INVOKEVIRTUAL, COORD, "setPlacingForAlignment$ui", "(Z)V", false);
        m.visitIincInsn(6, 1);
        m.visitJumpInsn(GOTO, catchLoop);
        m.visitLabel(catchDone);
        m.visitFrame(F_FULL, 9, new Object[]{MEASURE_PASS, COORD, INTEGER, MUTABLE_OBJECT_LIST, "java/util/List", INTEGER, INTEGER, TOP, "java/lang/Throwable"}, 0, new Object[]{});
        m.visitVarInsn(ALOAD, 8);
        m.visitInsn(ATHROW);

        m.visitTryCatchBlock(tryStart, tryEnd, catchAll, null);
        m.visitMaxs(5, 9);
        m.visitEnd();
        return m;
    }

    private static void emitRestoreLoop(MethodNode m, Label loop, Label done, Label isFalse, Label apply) {
        m.visitVarInsn(ALOAD, 0);
        m.visitMethodInsn(INVOKEVIRTUAL, MEASURE_PASS, "getLayoutNode", "()L" + LAYOUT_NODE + ";", false);
        m.visitMethodInsn(INVOKEVIRTUAL, LAYOUT_NODE, "getChildren$ui", "()Ljava/util/List;", false);
        m.visitVarInsn(ASTORE, 4);
        m.visitVarInsn(ALOAD, 4);
        m.visitMethodInsn(INVOKEINTERFACE, "java/util/List", "size", "()I", true);
        m.visitVarInsn(ISTORE, 5);
        m.visitInsn(ICONST_0);
        m.visitVarInsn(ISTORE, 6);
        m.visitLabel(loop);
        m.visitFrame(F_FULL, 7, new Object[]{MEASURE_PASS, COORD, INTEGER, MUTABLE_OBJECT_LIST, "java/util/List", INTEGER, INTEGER}, 0, new Object[]{});
        m.visitVarInsn(ILOAD, 6);
        m.visitVarInsn(ILOAD, 5);
        m.visitJumpInsn(IF_ICMPGE, done);
        m.visitVarInsn(ALOAD, 4);
        m.visitVarInsn(ILOAD, 6);
        m.visitMethodInsn(INVOKEINTERFACE, "java/util/List", "get", "(I)Ljava/lang/Object;", true);
        m.visitTypeInsn(CHECKCAST, LAYOUT_NODE);
        m.visitVarInsn(ASTORE, 7);
        m.visitVarInsn(ALOAD, 7);
        m.visitMethodInsn(INVOKEVIRTUAL, LAYOUT_NODE, "getOuterCoordinator$ui", "()L" + COORD + ";", false);
        m.visitVarInsn(ALOAD, 3);
        m.visitJumpInsn(IFNULL, isFalse);
        m.visitVarInsn(ALOAD, 3);
        m.visitVarInsn(ALOAD, 7);
        m.visitMethodInsn(INVOKEVIRTUAL, MUTABLE_OBJECT_LIST, "contains", "(Ljava/lang/Object;)Z", false);
        m.visitJumpInsn(GOTO, apply);
        m.visitLabel(isFalse);
        m.visitFrame(F_FULL, 8, new Object[]{MEASURE_PASS, COORD, INTEGER, MUTABLE_OBJECT_LIST, "java/util/List", INTEGER, INTEGER, LAYOUT_NODE}, 1, new Object[]{COORD});
        m.visitInsn(ICONST_0);
        m.visitLabel(apply);
        m.visitFrame(F_FULL, 8, new Object[]{MEASURE_PASS, COORD, INTEGER, MUTABLE_OBJECT_LIST, "java/util/List", INTEGER, INTEGER, LAYOUT_NODE}, 2, new Object[]{COORD, INTEGER});
        m.visitMethodInsn(INVOKEVIRTUAL, COORD, "setPlacingForAlignment$ui", "(Z)V", false);
        m.visitIincInsn(6, 1);
        m.visitJumpInsn(GOTO, loop);
        m.visitLabel(done);
        m.visitFrame(F_FULL, 7, new Object[]{MEASURE_PASS, COORD, INTEGER, MUTABLE_OBJECT_LIST, "java/util/List", INTEGER, INTEGER}, 0, new Object[]{});
    }

    static void verify(Map<String, byte[]> classes) {
        // 1) NodeCoordinator.placeSelf-MLgxB_4 必须包含 !isPlacingForAlignment$ui() 守卫
        ClassNode coord = readClass(classes, COORD);
        MethodNode placeSelf = singleMethod(coord, "placeSelf-MLgxB_4");
        boolean guarded = false;
        for (AbstractInsnNode insn : placeSelf.instructions) {
            if (insn instanceof MethodInsnNode call
                    && call.owner.equals(RECT_MANAGER)
                    && call.name.equals("recalculateRectIfDirty")) {
                for (AbstractInsnNode prev = call.getPrevious(); prev != null; prev = prev.getPrevious()) {
                    if (prev instanceof MethodInsnNode g
                            && g.owner.equals(COORD)
                            && g.name.equals("isPlacingForAlignment$ui")
                            && g.desc.equals("()Z")
                            && g.getNext() != null
                            && g.getNext().getOpcode() == IFNE) {
                        guarded = true;
                        break;
                    }
                    if (prev.getOpcode() == IF_ACMPNE) {
                        break;
                    }
                }
            }
        }
        require(guarded, "missing placeSelf isPlacingForAlignment guard");

        // 2) AlignmentLines 必须包含辅助方法并改写 recalculate$lambda$0
        ClassNode al = readClass(classes, ALIGNMENT_LINES);
        require(hasMethod(al, HELPER_IS_PLACING, DESC_OWNER_BOOL), "missing " + HELPER_IS_PLACING);
        require(hasMethod(al, HELPER_SET_PLACING, DESC_OWNER_SET_BOOL), "missing " + HELPER_SET_PLACING);
        require(hasMethod(al, HELPER_LAYOUT_CHILD, DESC_LAYOUT_CHILD), "missing " + HELPER_LAYOUT_CHILD);
        MethodNode recalc = singleMethod(al, "recalculate$lambda$0");
        int helperCalls = 0;
        for (AbstractInsnNode insn : recalc.instructions) {
            if (insn instanceof MethodInsnNode call) {
                if (call.owner.equals(ALIGNMENT_OWNER) && call.name.equals("layoutChildren")) {
                    throw new GradleException("Compose RectList patch: unpatched recalculate$lambda$0 layoutChildren");
                }
                if (call.owner.equals(ALIGNMENT_LINES) && call.name.equals(HELPER_LAYOUT_CHILD)) {
                    helperCalls++;
                }
            }
        }
        require(helperCalls == 1, "recalculate$lambda$0 helper call count=" + helperCalls);

        // 3) MeasurePassDelegate 必须包含辅助方法并改写 layoutChildrenBlock$lambda$0
        ClassNode mpd = readClass(classes, MEASURE_PASS);
        require(hasMethod(mpd, HELPER_PLACE_CHILDREN, DESC_PLACE_CHILDREN), "missing " + HELPER_PLACE_CHILDREN);
        MethodNode block = singleMethod(mpd, "layoutChildrenBlock$lambda$0");
        int placeCalls = 0;
        for (AbstractInsnNode insn : block.instructions) {
            if (insn instanceof MethodInsnNode call) {
                if (call.owner.equals(MEASURE_RESULT) && call.name.equals("placeChildren")) {
                    throw new GradleException("Compose RectList patch: unpatched layoutChildrenBlock$lambda$0 placeChildren");
                }
                if (call.owner.equals(MEASURE_PASS) && call.name.equals(HELPER_PLACE_CHILDREN)) {
                    placeCalls++;
                }
            }
        }
        require(placeCalls == 1, "layoutChildrenBlock$lambda$0 helper call count=" + placeCalls);
    }

    private static ClassNode readClass(Map<String, byte[]> classes, String internalName) {
        byte[] bytes = classes.get(internalName + ".class");
        require(bytes != null, "missing " + internalName);
        ClassNode c = new ClassNode(ASM9);
        new ClassReader(bytes).accept(c, 0);
        return c;
    }

    private static MethodNode singleMethod(ClassNode c, String name) {
        List<MethodNode> matches = c.methods.stream().filter(m -> m.name.equals(name)).toList();
        require(matches.size() == 1, "expected 1 method " + c.name + "." + name + ", got " + matches.size());
        return matches.get(0);
    }

    private static boolean hasMethod(ClassNode c, String name, String desc) {
        return c.methods.stream().anyMatch(m -> m.name.equals(name) && m.desc.equals(desc));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new GradleException("Compose RectList patch shape mismatch: " + message);
    }
}
