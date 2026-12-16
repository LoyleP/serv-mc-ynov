# 5. Tenir la charge : pool de connexions à la base

**Branche :** `feature/db-connection-pool`

## Le problème

Jusqu'ici, chaque action (connexion d'un joueur, clic dans le menu, `/classement`, `/verify`...) ouvrait une
**nouvelle connexion** à la base de données, puis la fermait. À 5 joueurs, ça passe. À 200, au moment d'un
lancement ou d'un événement où tout le monde se connecte en même temps, MariaDB peut refuser des connexions (limite
de 151 par défaut) et le serveur se met à ramer ou à afficher des erreurs. C'est une panne, donc un problème de
sécurité (disponibilité).

## Ce qui a changé

Le plugin garde maintenant **un petit groupe de connexions ouvertes et partagées** (un « pool »), 10 par défaut :

- jamais plus de 10 connexions à la fois, quel que soit le nombre de joueurs ;
- si les 10 sont occupées, une demande attend au plus 5 secondes, puis échoue proprement (« réessaie dans un
  instant ») au lieu de bloquer le serveur ;
- une connexion coupée par MariaDB (après une nuit sans activité par exemple) est détectée et remplacée ;
- une opération interrompue en plein milieu est annulée avant de réutiliser la connexion.

## Réglage

Dans `config.yml` : `database.pool-size: 10`. Inutile de le changer pour 200 joueurs.

## Ce que tu dois faire

Rien de plus que recompiler (`build.sh`) et recopier le jar.

## Ce qui a été testé

12 tests automatiques (`test.sh`), dont **200 demandes simultanées** : toutes servies, jamais plus de connexions
que la limite. Pas encore testé avec le vrai MariaDB.
