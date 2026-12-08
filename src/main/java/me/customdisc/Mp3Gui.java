package me.customdisc;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.List;

/** The right-click GUI of the MP3 player, built with Paper's dialog API (it has a real text field). */
public final class Mp3Gui {

    private final CustomDiscPlugin plugin;

    public Mp3Gui(CustomDiscPlugin plugin) {
        this.plugin = plugin;
    }

    public void open(Player player) {
        open(player, plugin.mp3().lastUrl(player));
    }

    private void open(Player player, String prefill) {
        Messages m = plugin.messages();
        String last = plugin.mp3().lastUrl(player);
        Mp3Manager.Session session = plugin.mp3().session(player);
        Component status = session != null
                ? m.component("gui-status-playing", Messages.text("title", session.track.title()))
                : m.component("gui-status-idle");

        ClickCallback.Options options = ClickCallback.Options.builder()
                .uses(ClickCallback.UNLIMITED_USES)
                .lifetime(Duration.ofMinutes(30))
                .build();

        ActionButton paste = ActionButton.create(m.component("gui-paste"), m.component("gui-paste-tip"), 120,
                DialogAction.customClick((view, audience) -> {
                    if (audience instanceof Player p) {
                        plugin.getServer().getScheduler().runTask(plugin, () -> open(p, plugin.mp3().lastUrl(p)));
                    }
                }, options));

        DialogAction copyAction = last != null
                ? DialogAction.staticAction(ClickEvent.copyToClipboard(last))
                : DialogAction.customClick((view, audience) -> {
                    if (audience instanceof Player p) {
                        plugin.getServer().getScheduler().runTask(plugin, () -> plugin.messages().send(p, "gui-no-link"));
                    }
                }, options);
        ActionButton copy = ActionButton.create(m.component("gui-copy"), m.component("gui-copy-tip"), 120, copyAction);

        ActionButton play = ActionButton.create(m.component("gui-play"), null, 120,
                DialogAction.customClick((view, audience) -> {
                    String text = view.getText("url");
                    if (audience instanceof Player p) {
                        plugin.getServer().getScheduler().runTask(plugin, () -> {
                            if (text == null || text.isBlank()) {
                                plugin.messages().send(p, "invalid-url");
                            } else {
                                plugin.mp3().play(p, text);
                            }
                        });
                    }
                }, options));

        ActionButton stop = ActionButton.create(m.component("gui-stop"), m.component("gui-stop-tip"), 120,
                DialogAction.customClick((view, audience) -> {
                    if (audience instanceof Player p) {
                        plugin.getServer().getScheduler().runTask(plugin, () -> plugin.mp3().stop(p, true));
                    }
                }, options));

        Dialog dialog = Dialog.create(builder -> builder.empty()
                .base(DialogBase.builder(m.component("gui-title"))
                        .body(List.of(
                                DialogBody.plainMessage(m.component("gui-body")),
                                DialogBody.plainMessage(status)))
                        .inputs(List.of(
                                DialogInput.text("url", m.component("gui-url-label"))
                                        .width(300)
                                        .initial(prefill == null ? "" : prefill)
                                        .maxLength(512)
                                        .build()))
                        .build())
                .type(DialogType.multiAction(List.of(paste, copy, play, stop), null, 2)));

        player.showDialog(dialog);
    }
}
