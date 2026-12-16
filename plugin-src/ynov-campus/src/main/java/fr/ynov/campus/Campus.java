package fr.ynov.campus;

import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Material;

/** A campus. {@code tag} is the short name shown in chat, {@code color} its colour there and on the board. */
public record Campus(String id, String name, Material icon, String tag, TextColor color) {}
