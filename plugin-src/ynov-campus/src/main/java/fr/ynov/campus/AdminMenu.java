package fr.ynov.campus;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

/**
 * /admin: every operator command as clickable text in the chat, under a path: Admin › Joueurs › Bob. Each part of the
 * path is a link back, and is also what one types: /admin joueurs Bob ycoins donner 500, with Tab. The lines run the
 * same commands as typing them: permissions, checks and the audit log stay in one place. Moderators who are not
 * operators only get players and reports.
 */
final class AdminMenu implements TabExecutor {

    private static final String[][] GAMES = {{"miam", "Miam"}, {"blackjack", "Blackjack"}, {"roulette", "Roulette"}, {"echecs", "Échecs"}, {"billard", "Billard"}};
    private static final String[][] SHORT = {{"30m", "30 minutes"}, {"2h", "2 heures"}, {"1d", "1 jour"}, {"3d", "3 jours"}, {"7d", "7 jours"}, {"30d", "30 jours"}};
    private static final int WIDTH = 310; // the chat is 320 pixels wide
    private static final int SHOWN = 40;  // names listed at once
    private static final long SURE_FOR = 60_000;

    private final YnovCampusPlugin plugin;
    private final ModerationStore reports;
    private List<ModerationStore.Report> open = List.of();
    /** The confirmation each operator has on screen: its path and when it was shown. An older link only shows it again. */
    private final Map<UUID, Map.Entry<String, Long>> asked = new HashMap<>();

    /** One line of a page. id: what is typed for it. */
    private record N(String id, String label, String hint, TextColor color, Do what) {}

    private sealed interface Do {}

    /** More lines. */
    private record Page(Function<Player, View> view) implements Do {}

    /** Something done at once. */
    private record Run(Consumer<Player> act) implements Do {}

    /** Something to write after the path. act returns the command to run for it, or "!" and what is wrong with it. */
    private record Ask(String what, BiFunction<Player, String, String> act) implements Do {}

    /** To confirm first; typed: by writing "oui", so that a wrong click does nothing. */
    private record Sure(String text, boolean typed, String command) implements Do {}

    /** other: what a word that is not in the list leads to (null if that is wrong), and write: the link to type one. */
    private record View(String text, List<N> items, String write, Function<String, N> other) {
        View(String text, List<N> items) {
            this(text, items, null, null);
        }
    }

    AdminMenu(YnovCampusPlugin plugin, ModerationStore reports) {
        this.plugin = plugin;
        this.reports = reports;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) sender.sendMessage("Run it in game.");
        else if (!allowed(p)) p.sendMessage(plugin.msg("mod-no-permission"));
        else go(p, args);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p) || !allowed(p) || args.length == 0) return List.of();
        N at = root();
        for (int i = 0; i < args.length - 1 && at != null; i++) at = at.what() instanceof Page g ? child(g.view().apply(p), args[i]) : null;
        if (at == null) return List.of();
        String typed = args[args.length - 1].toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        if (at.what() instanceof Page g) for (N n : g.view().apply(p).items()) out.add(n.id());
        if (at.what() instanceof Sure) out.add("oui");
        out.removeIf(s -> !s.toLowerCase(Locale.ROOT).startsWith(typed));
        return out;
    }

    private static boolean admin(Player p) {
        return p.hasPermission(YnovCampusPlugin.ADMIN);
    }

    private static boolean allowed(Player p) {
        return p.hasPermission(Moderation.MOD) || admin(p);
    }

    /** A command typed without its details opens its page. False if it has none. */
    boolean open(Player p, String command) {
        switch (command.toLowerCase(Locale.ROOT)) {
            case "mute" -> who(p, "Qui rendre muet ?", "muet");
            case "ban", "tempban" -> who(p, "Qui bannir ?", "bannir");
            case "unmute" -> who(p, "À qui rendre la parole ?", "parole");
            case "unban" -> who(p, "Qui débannir ?", "debannir");
            case "sanctions" -> who(p, "Les sanctions de qui ?", "sanctions");
            case "coins" -> who(p, "Les Ycoins de qui ?", "ycoins");
            case "set" -> who(p, "Qui change de campus ?", "campus");
            case "verify" -> who(p, "Qui vérifier ?", "verifier");
            case "unverify" -> who(p, "À qui retirer la vérification ?", "deverifier");
            case "points", "setspawn", "mark", "paste" -> go(p, "campus");
            case "portail" -> go(p, "portails");
            case "camera" -> go(p, "ecrans");
            case "casino" -> go(p, "machines");
            case "podium" -> go(p, "podium");
            case "shop" -> go(p, "boutique");
            case "territories" -> go(p, "territoires");
            case "event" -> go(p, "evenements");
            case "season" -> go(p, "saison");
            case "build", "lampes" -> go(p, "construction");
            case "onboarding" -> go(p, "reglages");
            default -> {
                return false;
            }
        }
        return true;
    }

    /** The players, each leading straight to one line of their page. */
    private void who(Player p, String question, String then) {
        List<Component> links = new ArrayList<>();
        List<String> names = names();
        for (String n : names) links.add(link("[" + n + "]", NamedTextColor.WHITE, null, "joueurs " + n + " " + then, false));
        links.add(link("[Écrire un pseudo…]", NamedTextColor.AQUA, null, "joueurs", true));
        List<String> labels = new ArrayList<>(names.stream().map(n -> "[" + n + "]").toList());
        labels.add("[Écrire un pseudo…]");
        show(p, List.of(root(), new N("joueurs", "Joueurs", null, null, null)), List.of("joueurs"), question, labels, links);
    }

    // ---- walking the path

    private void go(Player p, String... args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("signalements")) {
            plugin.async(() -> {
                try {
                    List<ModerationStore.Report> now = reports.openReports(20);
                    plugin.sync(() -> {
                        open = now;
                        walk(p, args);
                    });
                } catch (SQLException e) {
                    plugin.getLogger().warning("Reports failed: " + e.getMessage());
                    plugin.sync(() -> p.sendMessage(plugin.msg("error")));
                }
            });
        } else {
            walk(p, args);
        }
    }

    private void walk(Player p, String[] args) {
        if (!p.isOnline()) return;
        try {
            walk(p, new ArrayList<>(Arrays.asList(args)));
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Admin menu: " + String.join(" ", args), e);
            p.sendMessage(plugin.msg("error"));
        }
    }

    private void walk(Player p, List<String> args) {
        if (args.size() > 3 && args.get(1).equalsIgnoreCase("sur-mesure")) { // "diamond_ore, iron_ore" is one word here
            while (args.size() > 4 && args.get(3).endsWith(",")) args.set(3, args.get(3) + args.remove(4));
        }
        List<N> crumbs = new ArrayList<>(List.of(root()));
        List<String> path = new ArrayList<>();
        N at = crumbs.getFirst();
        for (int i = 0; i < args.size(); i++) {
            if (!(at.what() instanceof Page g)) {
                String rest = String.join(" ", args.subList(i, args.size())).trim();
                if (at.what() instanceof Ask a) {
                    String then = a.act().apply(p, rest);
                    if (then.startsWith("!")) {
                        show(p, crumbs, path, then.substring(1));
                    } else {
                        show(p, crumbs, path, null, List.of(), List.of());
                        p.performCommand(then);
                    }
                } else if (at.what() instanceof Sure s && rest.equalsIgnoreCase("oui") && sure(p, path)) {
                    show(p, crumbs, path, null, List.of(), List.of());
                    p.performCommand(s.command());
                } else {
                    show(p, crumbs, path, null);
                }
                return;
            }
            N next = child(g.view().apply(p), args.get(i));
            if (next == null) {
                show(p, crumbs, path, "« " + cut(args.get(i), 30) + " » n'existe pas ici.");
                return;
            }
            at = next;
            crumbs.add(at);
            path.add(at.id());
        }
        if (at.what() instanceof Run r) {
            show(p, crumbs, path, null, List.of(), List.of());
            r.act().accept(p);
        } else {
            show(p, crumbs, path, null);
        }
    }

    /** True once, and only if that very question was shown to them less than a minute ago. */
    private boolean sure(Player p, List<String> path) {
        Map.Entry<String, Long> was = asked.remove(p.getUniqueId());
        return was != null && was.getKey().equals(String.join(" ", path)) && System.currentTimeMillis() - was.getValue() < SURE_FOR;
    }

    private static N child(View v, String word) {
        for (N n : v.items()) if (n.id().equalsIgnoreCase(word)) return n;
        return v.other() == null ? null : v.other().apply(word);
    }

    // ---- writing in the chat

    /** The page at the end of this path. wrong: said in place of its usual text. */
    private void show(Player p, List<N> crumbs, List<String> path, String wrong) {
        String here = String.join(" ", path);
        List<String> labels = new ArrayList<>();
        List<Component> links = new ArrayList<>();
        String text = null;
        switch (crumbs.getLast().what()) {
            case Page g -> {
                View v = g.view().apply(p);
                text = v.text();
                for (N n : v.items()) {
                    String label = "[" + n.label() + (n.what() instanceof Ask ? "…]" : "]");
                    labels.add(label);
                    links.add(link(label, n.color(), n.hint(), (here + " " + n.id()).trim(), n.what() instanceof Ask));
                }
                if (v.write() != null) {
                    labels.add("[" + v.write() + "…]");
                    links.add(link("[" + v.write() + "…]", NamedTextColor.AQUA, null, here, true));
                }
            }
            case Ask a -> {
                text = a.what();
                labels.add("[Écrire…]");
                links.add(link("[Écrire…]", NamedTextColor.AQUA, null, here, true));
            }
            case Sure s -> {
                text = s.text() + (s.typed() ? " Pour confirmer, clique puis écris oui." : "");
                asked.put(p.getUniqueId(), Map.entry(here, System.currentTimeMillis()));
                String yes = s.typed() ? "[Confirmer…]" : "[Confirmer]";
                labels.add(yes);
                links.add(link(yes, NamedTextColor.RED, null, s.typed() ? here : here + " oui", s.typed()));
                labels.add("[Annuler]");
                links.add(link("[Annuler]", NamedTextColor.GRAY, null, String.join(" ", path.subList(0, path.size() - 1)), false));
            }
            case Run r -> { }
        }
        show(p, crumbs, path, wrong, text, labels, links);
    }

    private void show(Player p, List<N> crumbs, List<String> path, String text, List<String> labels, List<Component> links) {
        show(p, crumbs, path, null, text, labels, links);
    }

    private void show(Player p, List<N> crumbs, List<String> path, String wrong, String text, List<String> labels, List<Component> links) {
        TextComponent.Builder top = Component.text();
        for (int i = 0; i < crumbs.size(); i++) {
            if (i > 0) top.append(Component.text(" › ", NamedTextColor.DARK_GRAY));
            boolean last = i == crumbs.size() - 1;
            Component c = link(crumbs.get(i).label(), last ? NamedTextColor.WHITE : NamedTextColor.GOLD, null, String.join(" ", path.subList(0, i)), false);
            top.append(last ? c.decorate(TextDecoration.BOLD) : c);
        }
        if (!links.isEmpty()) p.sendMessage(Component.empty());
        p.sendMessage(top.build());
        if (wrong != null) p.sendMessage(Component.text(wrong, NamedTextColor.RED));
        if (text != null) p.sendMessage(Component.text(text, NamedTextColor.GRAY));
        TextComponent.Builder row = Component.text();
        int used = 0;
        for (int i = 0; i < links.size(); i++) {
            int w = width(labels.get(i));
            if (used > 0 && used + 4 + w > WIDTH) {
                p.sendMessage(row.build());
                row = Component.text();
                used = 0;
            }
            if (used > 0) row.append(Component.space());
            row.append(links.get(i));
            used += w + 4;
        }
        if (used > 0) p.sendMessage(row.build());
    }

    /** write: puts the command in the chat box to be finished, instead of running it. */
    private static Component link(String label, TextColor color, String hint, String path, boolean write) {
        String command = ("/admin " + path).trim();
        Component over = Component.text(command, NamedTextColor.DARK_GRAY);
        if (hint != null) over = Component.text(hint + "\n").append(over);
        return Component.text(label, color).hoverEvent(over)
                .clickEvent(write ? ClickEvent.suggestCommand(command + " ") : ClickEvent.runCommand(command));
    }

    /** About how many pixels this takes in the game's font, so that a link is never cut between two lines. */
    static int width(String s) {
        int w = 0;
        for (char c : s.toCharArray()) w += "i!',.:;|".indexOf(c) >= 0 ? 2 : c == 'l' ? 3 : "It[] îï".indexOf(c) >= 0 ? 4 : "fk()".indexOf(c) >= 0 ? 5 : 6;
        return w;
    }

    // ---- pages

    private N root() {
        return page("admin", "Admin", null, p -> {
            List<N> b = new ArrayList<>();
            b.add(page("joueurs", "Joueurs", "Ycoins, campus, téléportation, sanctions", q -> new View("Clique sur un joueur, ou écris un pseudo.",
                    names().stream().map(this::player).toList(), "Écrire un pseudo", n -> n.matches("[A-Za-z0-9_]{2,16}") ? player(n) : null)));
            b.add(page("signalements", "Signalements", "Les lire, y aller, les fermer", q -> new View(
                    open.isEmpty() ? "Aucun signalement ouvert." : "Clique sur un signalement.", open.stream().map(this::report).toList())));
            if (admin(p)) {
                b.add(page("evenements", "Événements", "Lancer ou arrêter un événement", q -> events()));
                b.add(page("campus", "Campus", "Visiter, points, terrain, point d'arrivée", q -> campuses(null, this::campus)));
                b.add(page("portails", "Portails", "Créer ou retirer un portail de jeu", q -> portals()));
                b.add(page("ecrans", "Écrans", "Poser ou retirer un écran, regarder un jeu", q -> screens()));
                b.add(page("machines", "Machines à sous", null, q -> slots()));
                b.add(page("podium", "Podium", "Les 3 plus riches", q -> podium()));
                b.add(page("boutique", "Boutique", "Vendeurs et panneaux", q -> shop()));
                b.add(page("territoires", "Territoires", "Agrandir ou déplacer un campus", this::land));
                b.add(page("construction", "Construction", "Coller, déplacer, lampes du spawn", q -> building()));
                b.add(page("monde", "Mode et météo", "Mode de jeu, heure, météo", q -> world()));
                b.add(page("saison", "Saison", "Remettre le classement à zéro", q -> season()));
                b.add(page("reglages", "Réglages", null, q -> settings()));
            }
            return new View(null, b);
        });
    }

    private static List<String> names() {
        return Bukkit.getOnlinePlayers().stream().map(Player::getName).sorted(String.CASE_INSENSITIVE_ORDER).limit(SHOWN).toList();
    }

    private N player(String n) {
        return new N(n, n, null, NamedTextColor.WHITE, new Page(p -> {
            boolean on = Bukkit.getPlayerExact(n) != null;
            List<N> b = new ArrayList<>();
            if (admin(p) && on) {
                b.add(run("aller", "Aller vers", "Te téléporte à ce joueur", q -> teleport(q, q, Bukkit.getPlayerExact(n))));
                b.add(run("venir", "Faire venir", "Téléporte ce joueur à toi", q -> teleport(q, Bukkit.getPlayerExact(n), q)));
                b.add(page("ycoins", "Ycoins", "Voir, donner ou retirer", q -> new View(null, List.of(
                        coins("donner", "Donner", n, 1), coins("retirer", "Retirer", n, -1), cmd("solde", "Voir son solde", null, "solde " + n)))));
                b.add(page("campus", "Changer de campus", null, q -> campuses("Son nouveau campus ?", c -> new N(c.id(), c.name(), null, c.color(),
                        new Run(x -> x.performCommand("campus set " + n + " " + c.id()))))));
                b.add(cmd("verifier", "Vérifier", "Sans adresse e-mail Ynov", "campus verify " + n));
                b.add(cmd("deverifier", "Retirer la vérification", null, "campus unverify " + n));
                b.add(sure("arrivee", "Recommencer l'arrivée", n + " retourne au hub et refait toutes les étapes.", false, "campus onboarding reset " + n));
            }
            b.add(cmd("profil", "Profil", null, "profil " + n));
            b.add(cmd("sanctions", "Ses sanctions", null, "sanctions " + n));
            b.add(page("muet", "Rendre muet", null, q -> new View("Clique sur la durée, puis écris la raison.", punish(n, true))));
            b.add(cmd("parole", "Rendre la parole", null, "unmute " + n));
            if (on && admin(p)) {
                b.add(ask("expulser", "Expulser", "Retour possible tout de suite", NamedTextColor.RED, "Écris la raison, le joueur la verra.", (q, why) -> {
                    if (why.length() < 3) return "!Il manque la raison.";
                    plugin.audit(q, "kicked " + n + ": " + why);
                    return "minecraft:kick " + n + " " + why;
                }));
            }
            b.add(new N("bannir", "Bannir", null, NamedTextColor.RED, new Page(q -> new View("Clique sur la durée, puis écris la raison.", punish(n, false)))));
            b.add(cmd("debannir", "Lever le ban", null, "unban " + n));
            return new View(on ? "En ligne." : "Hors ligne.", b);
        }));
    }

    private void teleport(Player by, Player who, Player to) {
        if (who == null || to == null) {
            by.sendMessage(plugin.msg("coins-unknown-player"));
            return;
        }
        plugin.audit(by, "teleported " + who.getName() + " to " + to.getName());
        OpCape.off(who).teleportAsync(to.getLocation());
    }

    private N coins(String id, String label, String n, int sign) {
        return ask(id, label, null, sign > 0 ? NamedTextColor.GREEN : NamedTextColor.RED, "Écris le montant, par exemple 500.", (q, s) -> {
            long v = number(s);
            if (v <= 0) return "!Écris un nombre entier, par exemple 500.";
            return "campus coins " + n + " " + sign * v;
        });
    }

    private List<N> punish(String n, boolean mute) {
        List<N> b = new ArrayList<>();
        for (String[] d : SHORT) b.add(punish(d[0].replace('d', 'j'), d[1], (mute ? "mute " : "tempban ") + n + " " + d[0] + " "));
        b.add(punish("definitif", "Définitif", mute ? "mute " + n + " perm " : "ban " + n + " "));
        return b;
    }

    private N punish(String id, String label, String command) {
        return ask(id, label, null, NamedTextColor.RED, "Écris la raison, le joueur la verra.", (q, why) -> {
            if (why.length() < 3) return "!Il manque la raison.";
            return command + why;
        });
    }

    private N report(ModerationStore.Report r) {
        return page(String.valueOf(r.id()), "#" + r.id() + " " + r.target() + " : " + cut(r.reason(), 34), "Signalé par " + r.reporter(), p -> new View(
                r.reporter() + " signale " + r.target() + ", il y a " + Durations.human(System.currentTimeMillis() - r.createdAt()) + " : " + r.reason(), List.of(
                        cmd("aller", "Aller sur place", null, "reports tp " + r.id()),
                        new N("joueur", "Voir " + r.target(), "Sanctions, profil", NamedTextColor.WHITE, player(r.target()).what()),
                        cmd("fermer", "Fermer", null, "reports close " + r.id()),
                        ask("note", "Fermer avec une note", null, NamedTextColor.WHITE, "Écris la note.", (q, note) -> {
                            return "reports close " + r.id() + " " + note;
                        }))));
    }

    private View events() {
        CampusEvents ev = plugin.events();
        List<N> b = new ArrayList<>();
        for (EventRules.Def d : ev.live()) {
            b.add(new N(d.id(), "Arrêter : " + cut(d.title(), 30), null, NamedTextColor.RED, new Page(q -> new View(null, List.of(
                    cmd("terminer", "Terminer et donner les récompenses", null, "campus event stop " + d.id()),
                    new N("annuler", "Annuler sans récompense", null, NamedTextColor.RED, new Run(x -> x.performCommand("campus event cancel " + d.id()))))))));
        }
        for (CampusEvents.Preset e : ev.presets()) {
            b.add(page(slug(e.title()), e.title(), ev.describe(e), q -> new View(ev.describe(e) + " Il commence tout de suite, pour combien de temps ?",
                    durations(t -> new Run(x -> ev.launch(x, e, t))))));
        }
        b.add(page("sur-mesure", "Sur mesure", "Choisir les cibles, le début et le titre", q -> new View("Que faut-il faire ?", List.of(
                page("miner", "Miner", null, x -> targets("mine")), page("tuer", "Tuer", null, x -> targets("kill")),
                page("pecher", "Pêcher", null, x -> length("fish", "any"))))));
        b.add(cmd("liste", "Voir tous les événements", null, "campus event list"));
        return new View("Choisis un événement à lancer.", b);
    }

    private static List<N> durations(Function<String, Do> then) {
        List<N> b = new ArrayList<>();
        for (String[] t : CampusEvents.DURATIONS) b.add(new N(t[0].replace('d', 'j'), t[1], null, NamedTextColor.WHITE, then.apply(t[0])));
        return b;
    }

    // Admin › Événements › Sur mesure › Miner › diamond_ore › 2h › maintenant › sans limite, then the title

    private View targets(String type) {
        return new View("Écris les cibles en anglais, séparées par des virgules : " + (type.equals("kill") ? "zombie,husk" : "diamond_ore,iron_ore") + ".", List.of(), "Écrire les cibles", s -> {
            String t = s.toLowerCase(Locale.ROOT);
            return t.matches("[a-z0-9_:]+(,[a-z0-9_:]+)*") && CampusEvents.unknown(type, t) == null ? page(t, t, null, x -> length(type, t)) : null;
        });
    }

    private View length(String type, String targets) {
        return new View("Pour combien de temps ?", durations(t -> new Page(x -> new View("Quand commence-t-il ?",
                List.of(page("maintenant", "Maintenant", null, y -> limit(type, targets, t, "now"))), "Écrire une date, ex. 2027-01-11T18:00",
                s -> s.toUpperCase(Locale.ROOT).matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d") ? page(s.toUpperCase(Locale.ROOT), s.toUpperCase(Locale.ROOT), null, y -> limit(type, targets, t, s.toUpperCase(Locale.ROOT))) : null))));
    }

    private View limit(String type, String targets, String length, String start) {
        String command = " " + type + " " + targets + " " + start + " " + length + " ";
        return new View("Combien au plus par joueur et par jour ?", List.of(title("sans-limite", "Sans limite", command + "0 ")), "Écrire un nombre",
                s -> number(s) > 0 && number(s) < 10_000_000 ? title(String.valueOf(number(s)), s + " par jour", command + number(s) + " ") : null);
    }

    private N title(String id, String label, String command) {
        return ask(id, label, null, NamedTextColor.WHITE, "Écris le titre pour créer l'événement.", (q, s) -> {
            if (s.length() < 3 || s.length() > 64) return "!Le titre fait entre 3 et 64 lettres.";
            return "campus event create perso-" + Long.toString(System.currentTimeMillis() / 1000, 36) + command + s;
        });
    }

    private View campuses(String text, Function<Campus, N> then) {
        return new View(text, plugin.campuses().stream().map(then).toList());
    }

    private N campus(Campus c) {
        return new N(c.id(), c.name(), null, c.color(), new Page(p -> new View(null, List.of(
                cmd("visiter", "Visiter", null, "visit " + c.id()),
                ask("points", "Donner des points", "Ou en retirer, avec -", NamedTextColor.WHITE, "Écris le nombre de points (- pour retirer), puis la raison si tu veux.", (q, s) -> {
                    String[] a = s.split(" ", 2);
                    long v = Math.abs(number(a[0].replaceFirst("^[+-]", "")));
                    if (!a[0].matches("[+-]?\\d+") || v == 0 || v > 100_000) return "!Écris un nombre entre 1 et 100000, par exemple 50 ou -50.";
                    return ("campus points " + c.id() + " " + (a[0].startsWith("-") ? -v : v) + " " + (a.length > 1 ? a[1] : "")).trim();
                }),
                grow("agrandir", "Agrandir le territoire", null, c),
                move("deplacer", "Déplacer le territoire", NamedTextColor.RED, c),
                sure("arrivee", "Point d'arrivée ici", "Les joueurs de " + c.name() + " arriveront là où tu es, en regardant comme toi.", false, "campus setspawn " + c.id()),
                sure("repere", "Repère du campus ici", "Pose le repère du campus là où tu es. Cela change des blocs.", false, "campus mark " + c.id() + " here"),
                sure("ile", "Recoller l'île", "Remet les blocs d'origine de l'île : ce qui a été construit dessus est remplacé.", true, "campus paste " + c.id())))));
    }

    private N grow(String id, String label, TextColor color, Campus c) {
        return new N(id, label, null, color == null ? NamedTextColor.YELLOW : color, new Page(p -> {
            boolean second = plugin.territories() != null && c.id().equals(plugin.territories().pending(p.getUniqueId()));
            return new View(second ? "Premier coin déjà posé. Va au coin opposé pour finir." : "Va dans un coin du terrain à ajouter et pose le premier coin.", List.of(
                    cmd("coin", second ? "Poser le 2e coin ici" : "Poser le 1er coin ici", null, "campus territories add " + c.id())));
        }));
    }

    private N move(String id, String label, TextColor color, Campus c) {
        String left = " Les constructions restent sur place et ne sont plus protégées.", cmd = "campus territories move " + c.id() + " ";
        return new N(id, label, null, color, new Page(p -> {
            List<N> b = new ArrayList<>();
            b.add(sure("ici", "Le mettre ici", "Le territoire sera centré sur toi, et ses joueurs arriveront là où tu es." + left, true, cmd + "here"));
            b.add(sure("hasard", "Nouvel endroit au hasard", "Un nouvel endroit est choisi, loin des autres campus." + left, true, cmd + "random"));
            if (plugin.territories() != null && plugin.territories().moved(c.id())) {
                b.add(sure("retour", "Remettre à l'ancienne place", "Le territoire et le point d'arrivée reviennent où ils étaient avant." + left, true, cmd + "back"));
            }
            return new View("Seul ce campus bouge.", b);
        }));
    }

    private View portals() {
        List<N> b = new ArrayList<>(), titled = new ArrayList<>();
        List<String[]> all = new ArrayList<>(List.of(GAMES));
        all.add(new String[] {"bientot", "Bientôt (fermé)"});
        for (String[] g : all) {
            b.add(cmd(g[0], g[1], null, "campus portail " + g[0]));
            titled.add(ask(g[0], g[1], null, NamedTextColor.WHITE, "Écris le titre à mettre au-dessus.", (q, s) -> {
                return "campus portail " + g[0] + " " + s;
            }));
        }
        b.add(page("titre", "Avec un autre titre", null, q -> new View("Clique sur le jeu, puis écris le titre à mettre au-dessus.", titled)));
        b.add(new N("retirer", "Retirer le portail proche", "À moins de 6 blocs", NamedTextColor.RED, new Run(q -> q.performCommand("campus portail retirer"))));
        return new View("Place-toi dans l'ouverture du cadre, puis choisis le jeu.", b);
    }

    private View screens() {
        List<N> b = new ArrayList<>(), watch = new ArrayList<>();
        for (String[] g : GAMES) {
            b.add(cmd(g[0], g[1], "Poser cet écran sur le mur", "campus camera " + g[0]));
            watch.add(cmd(g[0], g[1], null, "campus camera voir " + g[0]));
        }
        b.add(cmd("grand", "Grand écran", "Montre tous les jeux à tour de rôle", "campus camera grand"));
        b.add(new N("retirer", "Retirer l'écran proche", "À moins de 6 blocs", NamedTextColor.RED, new Run(q -> q.performCommand("campus camera retirer"))));
        b.add(page("voir", "Regarder un jeu", null, q -> new View(null, watch)));
        b.add(cmd("bots", "Faire jouer des bots", "Pendant 5 minutes", "campus camera test"));
        b.add(cmd("stop", "Arrêter les bots", null, "campus camera test stop"));
        b.add(cmd("mesures", "Mesures", null, "campus camera stats"));
        return new View("Regarde le mur où poser l'écran, puis choisis le jeu.", b);
    }

    private View slots() {
        List<N> b = new ArrayList<>();
        if (plugin.slots() != null) for (long bet : plugin.slots().bets()) b.add(cmd(String.valueOf(bet), "Machine à " + bet + " YC", null, "campus casino place " + bet));
        b.add(new N("retirer", "Retirer la machine proche", "À moins de 5 blocs", NamedTextColor.RED, new Run(q -> q.performCommand("campus casino remove"))));
        b.add(cmd("liste", "Liste et cagnotte", null, "campus casino list"));
        return new View("Regarde le bloc du milieu de l'écran de la machine, puis choisis la mise.", b);
    }

    private View podium() {
        List<N> b = new ArrayList<>();
        for (int i = 1; i <= 3; i++) b.add(cmd("place" + i, "Place " + i + " ici", null, "campus podium set " + i));
        for (int i = 1; i <= 3; i++) {
            int n = i;
            b.add(new N("retirer" + i, "Retirer la place " + i, null, NamedTextColor.RED, new Run(q -> q.performCommand("campus podium remove " + n))));
        }
        return new View("Place-toi là où le personnage doit être, en regardant comme lui.", b);
    }

    private View shop() {
        return new View(null, List.of(
                cmd("aller", "Y aller", null, "campus shop tp"),
                page("vendeur", "Placer un vendeur ici", null, q -> stalls("vendor")),
                page("etal", "Ouvrir un étal", "Voir ce qu'il vend", q -> stalls("open")),
                cmd("prix", "Panneau des prix", null, "campus shop board"),
                cmd("classement", "Panneau du classement", null, "campus shop board ranking"),
                cmd("jeux", "Panneau des jeux", null, "campus shop board jeux"),
                cmd("deplacer", "Déplacer le panneau proche", "À moins de 8 blocs", "campus shop board move"),
                sure("arrivee", "Arrivée de la boutique ici", "On arrivera à la boutique là où tu es.", false, "campus shop setspawn"),
                cmd("relire", "Relire shop.yml", "Après avoir changé les prix", "campus shop reload"),
                new N("retirer", "Retirer", "Le vendeur que tu regardes, ou le panneau à moins de 3 blocs", NamedTextColor.RED, new Run(q -> q.performCommand("campus shop remove")))));
    }

    private View stalls(String sub) {
        List<N> b = new ArrayList<>();
        if (plugin.shop() != null) for (Shop.Stall s : plugin.shop().stalls()) b.add(cmd(s.id(), s.name(), null, "campus shop " + sub + " " + s.id()));
        return new View(null, b);
    }

    private View land(Player p) {
        String half = plugin.territories() == null ? null : plugin.territories().pending(p.getUniqueId());
        Campus c = half == null ? null : plugin.campus(half);
        List<N> b = new ArrayList<>();
        if (c != null) {
            b.add(new N("coin", "2e coin ici : " + c.name(), null, NamedTextColor.GREEN, new Run(q -> q.performCommand("campus territories add " + c.id()))));
            b.add(cmd("abandonner", "Abandonner", "Rien n'est ajouté", "campus territories cancel"));
        }
        b.add(page("agrandir", "Agrandir un campus", null, q -> campuses("Quel campus ?", x -> grow(x.id(), x.name(), x.color(), x))));
        b.add(page("deplacer", "Déplacer un campus", null, q -> campuses("Quel campus ?", x -> move(x.id(), x.name(), x.color(), x))));
        b.add(cmd("ici", "À qui est ce terrain ?", null, "campus territories here"));
        b.add(cmd("liste", "Liste", null, "campus territories list"));
        b.add(sure("retirer", "Retirer le terrain ajouté ici", "Le terrain ajouté là où tu es redevient libre.", false, "campus territories remove"));
        return new View(c == null ? null : "Premier coin posé pour " + c.name() + ". Va au coin opposé.", b);
    }

    private View building() {
        boolean edit = Bukkit.getPluginManager().isPluginEnabled("WorldEdit");
        List<N> b = new ArrayList<>();
        if (edit) {
            b.add(cmd("coller", "Coller le presse-papier", "Il suit ton regard", "build carry"));
            b.add(cmd("deplacer", "Déplacer la sélection", null, "build move"));
            b.add(cmd("annuler", "Annuler", null, "build cancel"));
        }
        b.add(cmd("lampes", "Allumer les lampes du spawn", null, "campus lampes on"));
        b.add(cmd("sans-lampes", "Retirer les lampes du spawn", null, "campus lampes off"));
        return new View(edit ? "Le presse-papier est celui de WorldEdit (//copy)." : null, b);
    }

    private static View world() {
        return new View("L'heure et la météo changent pour tout le serveur.", List.of(
                cmd("survie", "Survie", null, "minecraft:gamemode survival"), cmd("creatif", "Créatif", null, "minecraft:gamemode creative"),
                cmd("spectateur", "Spectateur", null, "minecraft:gamemode spectator"), cmd("beau-temps", "Beau temps", null, "minecraft:weather clear"),
                cmd("jour", "Jour", null, "minecraft:time set 1000"), cmd("nuit", "Nuit", null, "minecraft:time set 13000")));
    }

    private View season() {
        return new View("En cours : " + plugin.season() + ". Une nouvelle saison remet les points des campus à zéro ; les anciennes restent enregistrées.", List.of(
                new N("changer", "Changer de saison", null, NamedTextColor.RED, new Page(q -> new View("Écris le nom de la nouvelle saison : lettres sans accent, chiffres et tirets.", List.of(),
                        "Écrire le nom", s -> {
                            String n = s.toLowerCase(Locale.ROOT);
                            return n.matches("[a-z0-9-]{1,32}") ? sure(n, n, "Le classement des campus repart de zéro et tout le serveur est prévenu.", true, "campus season set " + n) : null;
                        }))),
                cmd("liste", "Voir les saisons", null, "campus season list")));
    }

    private static View settings() {
        return new View(null, List.of(
                cmd("relire", "Relire la configuration", null, "campus reload"),
                cmd("classement", "Classement flottant ici", null, "campus board"),
                cmd("contour", "Contour du stand Ycoins", "Sur la sélection ou le bloc regardé", "campus onboarding contour"),
                cmd("sans-contour", "Retirer le contour", null, "campus onboarding contour retirer"),
                sure("hub", "Déplacer le hub ici", "Tout le monde arrivera ici, et la zone protégée se déplace aussi.", true, "campus setlobby"),
                sure("reperes", "Poser tous les repères", "Pose le repère de chaque campus. Cela change des blocs sur la carte.", true, "campus mark all"),
                sure("territoires", "Refaire tous les territoires", "Les territoires des campus changent de place : des constructions peuvent se retrouver chez un autre campus.", true, "campus territories generate")));
    }

    // ---- building blocks. Yellow leads further, white acts, red is to be careful with, … is to be finished by hand

    private static N page(String id, String label, String hint, Function<Player, View> view) {
        return new N(id, label, hint, NamedTextColor.YELLOW, new Page(view));
    }

    private static N run(String id, String label, String hint, Consumer<Player> act) {
        return new N(id, label, hint, NamedTextColor.WHITE, new Run(act));
    }

    private static N cmd(String id, String label, String hint, String command) {
        return run(id, label, hint, q -> q.performCommand(command));
    }

    private static N ask(String id, String label, String hint, TextColor color, String what, BiFunction<Player, String, String> act) {
        return new N(id, label, hint, color, new Ask(what, act));
    }

    private static N sure(String id, String label, String text, boolean typed, String command) {
        return new N(id, label, null, NamedTextColor.RED, new Sure(text, typed, command));
    }

    private static String slug(String s) {
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
    }

    private static long number(String s) {
        try {
            return Long.parseLong(s.replace(" ", ""));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
