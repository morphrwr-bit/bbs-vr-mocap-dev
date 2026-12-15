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
        UIButton blocky = new UIButton(IKey.raw("PROFILE 1: Blocky / rigid cubes"), (b) ->
            VrRecorder.setStyle(VrRecorder.Style.BLOCKY));
        UIButton articulated = new UIButton(IKey.raw("PROFILE 2: Articulated / joints + BBS IK"), (b) ->
            VrRecorder.setStyle(VrRecorder.Style.ARTICULATED));
        UIButton arm = new UIButton(IKey.raw("Arm capture (then press F8)"), (b) ->
        {
            Replay current = replay.get();
            if (current != null)
            {
                VrRecorder.arm(panel, current);
            }
        });

        return UI.column(5, 0, 20, blocky, articulated, arm);
    }
}
