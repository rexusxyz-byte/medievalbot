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
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;

/** Mengisi data gambar Mei; yang menggambarnya penggambar pemain bawaan game. */
public class MeiRenderer extends HumanoidMobRenderer<MeiEntity, AvatarRenderState, PlayerModel> {
    private static final Identifier[] SKINS = {skin(""), skin("_blink"), skin("_happy")};
    static final Identifier DEFAULT = SKINS[0];

    private static Identifier skin(String mood) {
        return Identifier.fromNamespaceAndPath("medievalbot", "textures/entity/yuki" + mood + ".png");
    }

    public MeiRenderer(EntityRendererProvider.Context context) {
        super(context, new PlayerModel(context.bakeLayer(ModelLayers.PLAYER_SLIM), true), 0.5f);
        addLayer(new HumanoidArmorLayer<>(this,
                ArmorModelSet.bake(ModelLayers.PLAYER_SLIM_ARMOR, context.getModelSet(),
                        part -> new HumanoidModel<AvatarRenderState>(part)),
                context.getEquipmentRenderer()));
    }

    private static Look look() {
        return MeiScreen.preview != null ? MeiScreen.preview : Look.get();
    }

    @Override
    public AvatarRenderState createRenderState() {
        return new AvatarRenderState();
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
        // State ini digambar oleh penggambar pemain milik game, yang memakai state.skin
        // (kalau tidak diisi hasilnya Steve), jadi skin dan bentuk lengan ditaruh di sini.
        Look look = look();
        Identifier texture = look.skin.isEmpty() ? null : Skins.texture(look.skin);
        if (texture == null) texture = SKINS[Math.floorMod(mei.mood(), SKINS.length)];
        state.skin = PlayerSkin.insecure(new ClientAsset.ResourceTexture(texture, texture), null, null,
                look.slim ? PlayerModelType.SLIM : PlayerModelType.WIDE);
    }

    @Override
    public Identifier getTextureLocation(AvatarRenderState state) {
        return state.skin.body().texturePath();
    }
}
