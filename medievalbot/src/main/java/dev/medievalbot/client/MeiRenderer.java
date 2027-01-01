package dev.medievalbot.client;

import dev.medievalbot.Look;
import dev.medievalbot.MeiEntity;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.ArmorModelSet;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.resources.Identifier;

/** Mei digambar dengan model pemain (lengan ramping), lengkap dengan armor dan barang di tangan. */
public class MeiRenderer extends HumanoidMobRenderer<MeiEntity, AvatarRenderState, PlayerModel> {
    private static final Identifier[] SKINS = {skin(""), skin("_blink"), skin("_happy")};
    static final Identifier DEFAULT = SKINS[0];

    private final PlayerModel slimModel, wideModel;

    private static class State extends AvatarRenderState {
        int mood;
    }

    private static Identifier skin(String mood) {
        return Identifier.fromNamespaceAndPath("medievalbot", "textures/entity/yuki" + mood + ".png");
    }

    public MeiRenderer(EntityRendererProvider.Context context) {
        super(context, new PlayerModel(context.bakeLayer(ModelLayers.PLAYER_SLIM), true), 0.5f);
        addLayer(new HumanoidArmorLayer<>(this,
                ArmorModelSet.bake(ModelLayers.PLAYER_SLIM_ARMOR, context.getModelSet(),
                        part -> new HumanoidModel<AvatarRenderState>(part)),
                context.getEquipmentRenderer()));
        slimModel = model;
        wideModel = new PlayerModel(context.bakeLayer(ModelLayers.PLAYER), false);
    }

    private static Look look() {
        return MeiScreen.preview != null ? MeiScreen.preview : Look.get();
    }

    @Override
    public AvatarRenderState createRenderState() {
        return new State();
    }

    @Override
    public void extractRenderState(MeiEntity mei, AvatarRenderState state, float partialTick) {
        super.extractRenderState(mei, state, partialTick);
        state.showHat = true;
        state.showJacket = true;
        state.showLeftPants = true;
        state.showRightPants = true;
        state.showLeftSleeve = true;
        state.showRightSleeve = true;
        ((State) state).mood = mei.mood();
        model = look().slim ? slimModel : wideModel;
    }

    @Override
    public Identifier getTextureLocation(AvatarRenderState state) {
        Look look = look();
        Identifier own = look.skin.isEmpty() ? null : Skins.texture(look.skin);
        if (own != null) return own;
        return SKINS[Math.floorMod(((State) state).mood, SKINS.length)];
    }
}
