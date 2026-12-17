# 19. Commande /profil

**Branche :** `feature/profile`

## L'idée

`/profil` (ou `/stats`) affiche sa propre fiche, et `/profil <pseudo>` celle d'un autre joueur, même s'il n'est
pas connecté :
- son campus, s'il est en ligne, et une coche ✔ s'il est vérifié étudiant ;
- ses points de la saison et son rang dans son campus (par exemple « 4e sur 31 ») ;
- ses quêtes du jour terminées ;
- sa contribution à l'événement inter-campus en cours.

La commande marche sur le lobby comme sur le survival.

## Vie privée et sécurité

- La fiche montre seulement ce que les classements montrent déjà. Elle n'affiche jamais les sanctions,
  l'adresse IP ni l'e-mail de vérification (qui n'est d'ailleurs pas stocké, voir rapport 3).
- Une seule demande toutes les 1,5 seconde par joueur, pour qu'on ne puisse pas surcharger la base de données en
  spammant la commande.
- Le pseudo tapé est vérifié avant toute recherche.

## Ce que tu dois faire

Recompiler et recopier le jar. **Si ton `config.yml` existe déjà**, copie-y les messages `profile-...` depuis le
nouveau `config.yml`.

## Ce qui a été testé

- La requête du rang exécutée sur SQLite (égalités, joueur sans points, bonus d'événement exclu).
- Vérification de syntaxe ; les 9 séries de tests passent.
- **Pas encore testé dans un vrai serveur Paper.**
