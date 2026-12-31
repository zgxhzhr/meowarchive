package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.world.attribute.EnvironmentAttributes;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;

/** 仅向预览快照补充少量被动生物，绝不调用 addFreshEntity 或修改世界时间。 */
final class TerrainWildlife {
    private static final MobCategory[] GROUPS = {
            MobCategory.CREATURE, MobCategory.WATER_CREATURE, MobCategory.WATER_AMBIENT
    };

    // 以整片区域计数，已有动物也占名额。标准 16×16 区块最多展示约 40 只。
    static int budget(int chunks, int existing) {
        return Math.max(0, Math.min(48, (chunks*5+31)/32) - existing);
    }

    static void preview(ServerLevel level, StructureData data, ResourceKey<Biome> target) {
        if (!level.dimensionType().hasSkyLight()) return;
        int existing = data.entities.size();
        int wildlife = 0;
        for (var snap : data.entities) {
            var type = BuiltInRegistries.ENTITY_TYPE.getOptional(snap.type);
            if (type.isPresent()) {
                for (var group : GROUPS) if (type.get().getCategory() == group) wildlife++;
            }
        }
        int remaining = budget(data.sizeX * data.sizeZ / 256, wildlife);
        if (remaining == 0) return;
        var random = RandomSource.create(level.getSeed() ^ data.id.hashCode());
        var origin = data.tintOrigin;
        var occupied = new ArrayList<AABB>();
        try {
            for (int attempt=0; attempt<128 && remaining>0; attempt++) {
                int radius = attempt%3 == 0 ? 36 : data.sizeX/2-12;
                int x = origin.getX()+data.sizeX/2+random.nextInt(2*radius)-radius;
                int z = origin.getZ()+data.sizeZ/2+random.nextInt(2*radius)-radius;
                var chunk = level.getChunk(x>>4,z>>4);
                int top = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x&15,z&15);
                boolean water = !chunk.getFluidState(new BlockPos(x,top,z)).isEmpty();
                var category = GROUPS[water ? 1+random.nextInt(2) : 0];
                var biome = data.tintBiomes.getBiome(new BlockPos(x,top,z));
                if (!biome.is(target)) continue;
                // 26.4 起刷怪表不再是 Biome 字段，改由环境属性系统按位置提供。
                var settings = level.environmentAttributes().getValue(
                        EnvironmentAttributes.NATURAL_MOB_SPAWNS, new BlockPos(x, top, z));
                var selection = settings == null ? java.util.Optional.<net.minecraft.world.level.biome.MobSpawnSettings.SpawnerData>empty()
                        : settings.getMobsInCategory(category).getRandom(random);
                if (selection.isEmpty()) continue;
                var entry = selection.get();
                var type = entry.type();
                if (type.getCategory()!=category || !type.isEnabled(level.enabledFeatures())) continue;
                int max = Math.min(5, Math.min(remaining, entry.count().maxInclusive()));
                if (max<1) continue;
                int min = Math.max(1,Math.min(max,entry.count().minInclusive()));
                int groupSize = min+random.nextInt(max-min+1);
                SpawnGroupData groupData = null;
                for (int n=0; n<10 && groupSize>0; n++) {
                    int px = n==0 ? x : x+random.nextInt(11)-5;
                    int pz = n==0 ? z : z+random.nextInt(11)-5;
                    // 相邻的同组生物复用已加载区块，避免每次尝试都触发新的区块加载。
                    if ((px>>4)!=(x>>4) || (pz>>4)!=(z>>4)) continue;
                    int ground = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,px&15,pz&15);
                    int y = water ? ground-1-random.nextInt(3) : ground+1;
                    if (y<=origin.getY() || y+3>=origin.getY()+data.sizeY) continue;
                    var pos = new BlockPos(px,y,pz);
                    if (!data.tintBiomes.getBiome(pos).is(target) || level.getBrightness(LightLayer.SKY,pos)<9) continue;
                    if (!SpawnPlacements.isSpawnPositionOk(type,level,pos)
                            || !SpawnPlacements.checkSpawnRules(type,level,EntitySpawnReason.NATURAL,pos,random)) continue;
                    if (!(type.create(level,EntitySpawnReason.NATURAL) instanceof Mob mob)) continue;
                    mob.snapTo(px+.5,y,pz+.5,random.nextFloat()*360,0);
                    if (!mob.checkSpawnObstruction(level) || occupied.stream().anyMatch(mob.getBoundingBox()::intersects)) continue;
                    groupData = mob.finalizeSpawn(level,level.getCurrentDifficultyAt(pos),EntitySpawnReason.NATURAL,groupData);
                    var id = BuiltInRegistries.ENTITY_TYPE.getKey(type);
                    CompoundTag tag = new CompoundTag();
                    try {
                        var output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
                        mob.saveWithoutId(output);
                        tag = output.buildResult();
                    } catch (Throwable failure) {
                        ExporterLog.LOG.debug("预览生物 NBT 读取失败 {}: {}", id, failure.toString());
                    }
                    tag.putString("id",id.toString());
                    data.entities.add(new StructureData.EntitySnap(id,px+.5-origin.getX(),y-origin.getY(),
                            pz+.5-origin.getZ(),tag.toString()));
                    occupied.add(mob.getBoundingBox().inflate(.25));
                    groupSize--;
                    remaining--;
                }
            }
        } finally {
            if (data.entities.size()>existing) {
                var source=data.meta.getAsJsonObject("terrainSource");
                source.addProperty("previewEntityStart",existing);
                source.addProperty("previewEntities",data.entities.size()-existing);
            }
        }
    }
}
