package dev.medievalbot;

import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.OpenDoorGoal;
import net.minecraft.world.level.Level;

/** Tubuh Mei: mob sungguhan, jadi jalan, lompat, dan animasinya diurus game. */
public class MeiEntity extends PathfinderMob {
    private static final EntityDataAccessor<Integer> MOOD =
            SynchedEntityData.defineId(MeiEntity.class, EntityDataSerializers.INT);

    public static EntityType<MeiEntity> TYPE;

    public static void register() {
        ResourceKey<EntityType<?>> key = ResourceKey.create(Registries.ENTITY_TYPE,
                Identifier.fromNamespaceAndPath("medievalbot", "mei"));
        TYPE = Registry.register(BuiltInRegistries.ENTITY_TYPE, key,
                EntityType.Builder.of(MeiEntity::new, MobCategory.MISC).sized(0.6f, 1.8f).eyeHeight(1.62f)
                        .clientTrackingRange(10).updateInterval(2).noSave().build(key));
        FabricDefaultAttributeRegistry.register(TYPE, PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20)
                .add(Attributes.MOVEMENT_SPEED, 0.31) // kira-kira secepat pemain berjalan
                .add(Attributes.FOLLOW_RANGE, 48));
    }

    public MeiEntity(EntityType<? extends PathfinderMob> type, Level level) {
        super(type, level);
        getNavigation().getNodeEvaluator().setCanOpenDoors(true);
    }

    @Override
    protected void registerGoals() {
        goalSelector.addGoal(0, new OpenDoorGoal(this, true));
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(MOOD, 0);
    }

    /** 0 biasa, 1 kedip, 2 senang. */
    public int mood() { return entityData.get(MOOD); }

    public void setMood(int mood) { entityData.set(MOOD, mood); }

    @Override
    public void aiStep() {
        updateSwingTime(); // supaya ayunan tangan kelihatan
        super.aiStep();
    }
}
