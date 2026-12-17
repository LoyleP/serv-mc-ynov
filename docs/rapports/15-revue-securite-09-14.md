# 15. Revue de sécurité des fonctionnalités 9 à 14

**Branche :** `fix/security-review-09-14`

J'ai relu à froid tout le code ajouté aux rapports 9 à 14, en cherchant comment un joueur malin pourrait
contourner les règles. Voici ce qui a été trouvé et corrigé.

| Gravité | Problème trouvé | Correction |
|---|---|---|
| Importante | Pendant une panne de la base de données, **un joueur banni pouvait se reconnecter** | Chaque serveur garde en mémoire la liste des bannis (rafraîchie toutes les 30 s) et l'utilise quand la base ne répond pas |
| Moyenne | Un modérateur pouvait bannir un admin **qui n'était pas connecté** | Les ops sont protégés même hors ligne : seul un admin peut les sanctionner |
| Moyenne | Événements : passé 4096 blocs posés dans un même coin, les blocs suivants n'étaient plus mémorisés et **recomptaient quand on les reminait** | Au-delà de cette limite, le serveur refuse simplement de poser le bloc à cet endroit |
| Moyenne | `/cc <message>` reposait sur un détail de fonctionnement de Paper : dans un cas rare, un message prévu pour le campus aurait pu partir dans le **chat général** | Le message de campus est maintenant lié à son texte exact et valable 5 secondes. Il ne peut plus partir ailleurs ni s'appliquer à un autre message. `/cc /commande` est refusé |
| Faible | Un texte de signalement pouvait contenir des caractères invisibles qui **retournent ou cachent** une partie du texte affiché aux modérateurs | Ces caractères sont supprimés. La coupure à 200 caractères n'abîme plus les emojis |
| Faible | Un mute posé au mauvais moment pouvait être « oublié » pendant 30 secondes | Le rafraîchissement garde les sanctions toutes récentes |
| Faible | Le lobby comptait des actions d'événement pour rien, et une téléportation pouvait partir après la mort du joueur | Comptage limité au survival ; téléportation annulée si le joueur est mort, sans consommer son délai |

**Rien à corriger** sur la page de stats et le pont Discord. J'ai revérifié :
- la page n'interprète jamais le texte comme du code ;
- la page n'est jamais lue à moitié écrite, et seul `stats.json` est servi depuis le dossier des données ;
- seule une adresse de webhook Discord est acceptée, aucun message ne peut notifier qui que ce soit, et l'URL
  n'apparaît dans aucun log.

## Ce que tu dois faire

Recompiler et recopier le jar, comme d'habitude. Rien à changer dans la config (deux messages ont été ajoutés :
`cc-no-command` et `event-chunk-full`, à recopier si ton `config.yml` existe déjà).

## Ce qui a été testé

- 6 nouveaux tests automatiques sur le nettoyage du texte des joueurs ; les 8 séries de tests passent.
- Vérification de syntaxe de tout le plugin.
- **Toujours pas testé dans un vrai serveur Paper** : c'est maintenant l'étape la plus utile.
