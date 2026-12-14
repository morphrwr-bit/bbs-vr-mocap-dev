package com.bbsvr.mocap;

import mchorse.bbs_mod.api.BBSAddonMod;
import mchorse.bbs_mod.api.BBSApi;
import mchorse.bbs_mod.api.Subscribe;
import mchorse.bbs_mod.api.client.events.RegisterReplayActionsEvent;
import mchorse.bbs_mod.film.replays.Replay;
import mchorse.bbs_mod.l10n.keys.IKey;
import mchorse.bbs_mod.ui.film.UIFilmPanel;
import mchorse.bbs_mod.ui.framework.elements.UIElement;
import mchorse.bbs_mod.ui.framework.elements.buttons.UIButton;
import mchorse.bbs_mod.ui.utils.UI;

import java.util.function.Supplier;

public class VrMocapClient implements BBSAddonMod
{
    @Subscribe
    public void onReplayActions(RegisterReplayActionsEvent event)
    {
        BBSApi.requireVersion("bbsvrmocap", 2);
        event.register(VrMocapClient::createControls);
    }

    private static UIElement createControls(UIFilmPanel panel, Supplier<Replay> replay)
    {
        UIButton arm = new UIButton(IKey.raw("Arm VR recording (Transform + Pose)"), (b) ->
        {
            Replay current = replay.get();
            if (current != null)
            {
                VrRecorder.arm(panel, current);
            }
        });

        UIButton leftArm = new UIButton(IKey.raw("Cycle LEFT ARM: FK / BBS IK / Hybrid"), (b) -> VrRecorder.cycleLeftArmMode());
        UIButton rightArm = new UIButton(IKey.raw("Cycle RIGHT ARM: FK / BBS IK / Hybrid"), (b) -> VrRecorder.cycleRightArmMode());
        UIButton leftLeg = new UIButton(IKey.raw("Cycle LEFT LEG: FK / BBS IK / Hybrid"), (b) -> VrRecorder.cycleLeftLegMode());
        UIButton rightLeg = new UIButton(IKey.raw("Cycle RIGHT LEG: FK / BBS IK / Hybrid"), (b) -> VrRecorder.cycleRightLegMode());

        return UI.column(5, 0, 20, arm, leftArm, rightArm, leftLeg, rightLeg);
    }
}
