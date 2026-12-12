package io.github.zgxhzhr.meowarchive.exporter.recipe;

/**
 * 配方内容的规范签名。两个用途：
 * <ul>
 *   <li>拿不到稳定 id 时的兜底 id；</li>
 *   <li>判断"同 id 的两条到底是不是同一条配方"——JEI 自造类别的 id
 *       信息量有限，不同配方可能算出同一个名字，靠签名才能识破。</li>
 * </ul>
 */
public final class RecipeSignature {
    private RecipeSignature() {
    }

    public static String of(RecipeRecord record) {
        StringBuilder sb = new StringBuilder();
        record.outputs.forEach(o -> sb.append(o.registerName).append('x').append(o.count).append('|'));
        sb.append("<-");
        record.inputs.forEach(i -> sb.append(i.kind).append(':')
                .append(i.registerName).append(i.tag)
                .append(i.candidates).append('x').append(i.count).append('|'));
        return sb.toString();
    }

    /** 短哈希，用于给碰撞的 id 加后缀。 */
    public static String shortHash(String signature) {
        return Hashes.sha256Hex(signature).substring(0, 8);
    }
}
