# 1. Sécurité du plugin YnovCampus

**Branche :** `feature/plugin-security` (déjà mergée dans `main`)

## En bref

Quatre petites protections dans le plugin, sans rien changer pour un joueur normal.

| Avant | Problème | Maintenant |
|---|---|---|
| Chaque clic dans le menu campus et chaque `/play` interrogeait la base de données | Un joueur qui clique en boucle (ou un bot) pouvait la surcharger et faire ramer tout le monde | 1,5 seconde minimum entre deux actions d'un même joueur |
| Le lobby bloquait les clics et les objets jetés | On pouvait encore glisser des objets ou échanger de main (touche F) | Ces deux gestes sont aussi bloqués pour les non-admins |
| Les commandes admin ne laissaient pas de trace | Impossible de savoir qui a changé le campus d'un joueur ou un spawn | Chaque `/campus set`, `setspawn`, `paste`, `reload` est écrit dans la console avec `[audit]` et le nom de l'auteur |
| Le mot de passe de la base était écrit dans `config.yml` | Ce fichier circule (copies, captures d'écran, git) | Il peut être donné par la variable d'environnement `YNOV_CAMPUS_DB_PASSWORD` |

## Ce que tu dois faire

- Recompiler le plugin (`build.sh`) et le recopier sur les deux serveurs.
- En production seulement : laisse `database.password` vide dans `config.yml` et définis la variable
  `YNOV_CAMPUS_DB_PASSWORD` dans l'environnement du serveur (par exemple dans le service systemd).
- Pour retrouver qui a fait quoi : cherche `[audit]` dans les logs du serveur.
