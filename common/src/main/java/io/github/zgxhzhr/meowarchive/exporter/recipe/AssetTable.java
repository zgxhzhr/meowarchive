package io.github.zgxhzhr.meowarchive.exporter.recipe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 资产表：一张表同时承载两类键。插入顺序即写出顺序（键唯一）。
 *
 * <p>同一个键重复插入时：内容相同则静默忽略；内容不同则记一条警告并保留先到的那个，
 * 因为键本身是内容/身份的承诺，冲突说明上游算错了键。
 */
public final class AssetTable {
    private final Map<String, RecipeAsset> assets = new LinkedHashMap<>();
    private final List<String> warnings = new ArrayList<>();

    /** 返回是否新增（同键同内容时返回 false）。 */
    public boolean add(RecipeAsset asset) {
        if (asset == null || asset.key() == null || asset.key().trim().isEmpty()) {
            warnings.add("asset-blank-key");
            return false;
        }
        RecipeAsset existing = assets.get(asset.key());
        if (existing != null) {
            if (!existing.samePayload(asset)) {
                warnings.add("asset-key-collision:" + asset.key());
            }
            return false;
        }
        assets.put(asset.key(), asset);
        return true;
    }

    public RecipeAsset get(String key) {
        return key == null ? null : assets.get(key);
    }

    public boolean contains(String key) {
        return key != null && assets.containsKey(key);
    }

    public int size() {
        return assets.size();
    }

    /** 按键字典序排好的资产，用于确定性写盘。 */
    public List<RecipeAsset> sorted() {
        List<RecipeAsset> list = new ArrayList<>(assets.values());
        list.sort(new Comparator<RecipeAsset>() {
            @Override
            public int compare(RecipeAsset a, RecipeAsset b) {
                return a.key().compareTo(b.key());
            }
        });
        return list;
    }

    public List<String> warnings() {
        return warnings;
    }
}
