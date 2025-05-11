package de.coryson.enderchest;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.entity.Player;

public class CommandErrorHelper {

    public static void sendCommandError(Player player, String suggestionCommand) {
        String commandLabel = suggestionCommand.trim().replaceFirst("^/", "").trim();
        player.sendMessage(Component.text("Unbekannter oder unvollständiger Befehl, siehe unten für Fehler ", NamedTextColor.RED));
        player.sendMessage(Component.text()
                .append(Component.text(commandLabel, NamedTextColor.GRAY))
                .append(Component.text("<--[HIER]", NamedTextColor.RED, TextDecoration.ITALIC))
                .clickEvent(ClickEvent.suggestCommand(suggestionCommand)));
    }

}