package io.github.zgxhzhr.meowarchive.exporter.recipe.jei;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.recipe.AssetTable;
import io.github.zgxhzhr.meowarchive.exporter.recipe.Hashes;
import io.github.zgxhzhr.meowarchive.exporter.recipe.Layout;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeArchiveWriter;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeAsset;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeCollector;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeFilter;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipePreviewWriter;
import io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeRecord;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * JEI 侧的导出编排：provider 采集记录与图片，再交给归档与预览页写出器。
 */
public final class JeiExportService {

    public record Result(int recipes, int assets, long bytes, String message) {
    }

    private JeiExportService() {
    }

    public static Result run(String namespace, Path root) {
        return run(namespace, root, -1);
    }

    public static Result run(String namespace, Path root, int limit) {
        AssetTable assets = new AssetTable();
        List<RecipeRecord> records = new ArrayList<>();
        JeiRecipeProvider provider = new JeiRecipeProvider();
        provider.setNamespace(namespace);
        provider.setLimit(limit);
        provider.setImageSink(image -> storeImage(assets, image));
        provider.collect(RecipeFilter.ofNamespaces(List.of(namespace)),
                new RecipeCollector() {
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
            String message = "JEI 配方导出完成：%d 条，%d 个资产，%d 字节，预览 %s"
                    .formatted(written.recipeCount(), written.assetCount(),
                            written.totalBytes(), preview.getFileName());
            ExporterLog.LOG.info(message);
            return new Result(written.recipeCount(), written.assetCount(),
                    written.totalBytes(), message);
        } catch (Exception e) {
            ExporterLog.LOG.error("JEI 配方导出写出失败", e);
            return new Result(records.size(), assets.size(), 0, "写出失败：" + e);
        }
    }

    private static String storeImage(AssetTable assets, BufferedImage image) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            byte[] png = out.toByteArray();
            String key = "bg:" + Hashes.sha256Hex(png).substring(0, 16);
            assets.add(new RecipeAsset(key, RecipeAsset.TYPE_BACKGROUND,
                    image.getWidth(), image.getHeight(),
                    Base64.getEncoder().encodeToString(png)));
            return key;
        } catch (Exception e) {
            ExporterLog.LOG.warn("JEI 图片入库失败: {}", e.toString());
            return "";
        }
    }
}
