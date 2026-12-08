package io.github.zgxhzhr.meowarchive.exporter.recipe.rei;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable;
import io.github.zgxhzhr.meowarchive.exporter.recipe.Layout;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeArchiveWriter;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeFilter;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipePreviewWriter;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeRecord;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * REI 侧的导出编排：provider 收集记录、图片进 {@link AssetTable}，
 * 再交给现有的归档与预览页写出器。
 *
 * <p>刻意做成"一次性、同步"的入口：REI 的批量导出本身是阻塞的（每条配方都要
 * 开一个离屏 framebuffer），分帧没有意义，反而更难判断进度。
 */
public final class ReiExportService {

    public record Result(int recipes, int assets, long bytes, String message) {
    }

    private ReiExportService() {
    }

    public static Result run(String namespace, Path root) {
        return run(namespace, root, -1);
    }

    public static Result run(String namespace, Path root, int limit) {
        AssetTable assets = new AssetTable();
        List<RecipeRecord> records = new ArrayList<>();
        ReiRecipeProvider provider = new ReiRecipeProvider();
        provider.setLimit(limit);
        provider.setImageSink((image, keyHint) -> storeImage(assets, image));
        // RecipeCollector 带默认方法，不是函数接口，用匿名实现最稳妥
        provider.setNamespace(namespace);
        provider.collect(RecipeFilter.ofNamespaces(List.of(namespace)),
                new io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeCollector() {
                    @Override
                    public void accept(RecipeRecord record) {
                        records.add(record);
                    }

                    @Override
                    public AssetTable assets() {
                        return assets;
                    }
                });
        try {
            RecipeArchiveWriter.Result written = RecipeArchiveWriter.write(
                    root, namespace, records, assets, Layout.INLINE);
            Path preview = RecipePreviewWriter.write(
                    root, namespace, written.records(), assets, Layout.INLINE);
            String message = "REI 配方导出完成：%d 条，%d 个资产，%d 字节，预览 %s"
                    .formatted(written.recipeCount(), written.assetCount(),
                            written.totalBytes(), preview.getFileName());
            ExporterLog.LOG.info(message);
            return new Result(written.recipeCount(), written.assetCount(), written.totalBytes(), message);
        } catch (Exception e) {
            ExporterLog.LOG.error("REI 配方导出写出失败", e);
            return new Result(records.size(), assets.size(), 0, "写出失败：" + e);
        }
    }


    private static String storeImage(AssetTable assets,
                                     com.mojang.blaze3d.platform.NativeImage image) {
        ExporterLog.LOG.info("storeImage 进入: {}x{}", image.getWidth(), image.getHeight());
        try {
            Path tmp = Files.createTempFile("meowarchive-rei-", ".png");
            image.writeToFile(tmp.toFile());
            byte[] png = Files.readAllBytes(tmp);
            Files.deleteIfExists(tmp);
            String key = "bg:" + io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes.sha256Hex(png).substring(0, 16);
            boolean added = assets.add(new RecipeAsset(key, RecipeAsset.TYPE_BACKGROUND,
                    image.getWidth(), image.getHeight(),
                    java.util.Base64.getEncoder().encodeToString(png)));
            ExporterLog.LOG.info("storeImage 出: key={} added={} png={}B", key, added, png.length);
            // 相同内容已在表里也要把键交回去，否则后续同图记录会丢图
            return key;
        } catch (Exception e) {
            ExporterLog.LOG.warn("REI 图片入库失败: {}", e.toString());
            return "";
        }
    }
}








