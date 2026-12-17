# 17. Sécurité du serveur de jeu : attaques, triche, grief

**Branche :** `feature/server-hardening`

Le but : qu'un joueur ne puisse pas faire tomber le serveur, tricher contre les autres ou détruire leurs
constructions, et que le serveur tienne face aux attaques réseau (DDoS).

## 1. Attaques réseau (DDoS)

| Menace | Protection |
|---|---|
| Grosse attaque DDoS | L'anti-DDoS d'OVH, inclus avec le VPS, filtre avant que ça arrive chez nous (déjà prévu, voir `SECURITE.md`) |
| Inondation de connexions (SYN flood) | **Nouveau :** `harden-vps.sh` règle le système pour continuer à répondre pendant une inondation, et rejette les paquets falsifiés |
| Inondation de connexions Minecraft | Velocity limite déjà les connexions par adresse IP (vérifié par `preflight.py`) |
| Armée de faux comptes (bots) | **Nouveau :** au-delà de 40 nouveaux comptes non vérifiés par minute, les suivants doivent réessayer une minute plus tard. Les étudiants vérifiés passent toujours |
| Client modifié qui envoie des milliers de paquets | Limiteur de paquets de Paper, maintenant vérifié à chaque démarrage |

## 2. Faire laguer ou planter le serveur exprès

| Menace | Protection |
|---|---|
| Fermes géantes (des centaines d'animaux au même endroit) | **Nouveau :** reproduction, œufs et golems bloqués au-delà de 24 créatures du même type dans un même bloc de terrain (16×16) |
| Machines à lag en redstone | Moteur de redstone optimisé de Paper (`ALTERNATE_CURRENT`), presque identique au moteur normal |
| Grosses explosions de TNT | Explosions optimisées |
| Bloc de terrain rempli de flèches, de boules de neige… jusqu'au plantage | Limite de ces objets par bloc de terrain sauvegardé |
| Livres géants, spam de commandes | Limites de Paper, vérifiées à chaque démarrage |

## 3. Tricher ou s'en prendre aux autres joueurs

| Menace | Protection |
|---|---|
| X-ray (voir les minerais à travers le sol) | **Nouveau :** l'anti-xray de Paper est activé sur le survival |
| Duplication d'objets, casser la bedrock | Les réglages « exploits » de Paper doivent rester désactivés : en production, le serveur **refuse de démarrer** sinon |
| Fly | Le serveur expulse les joueurs qui volent sans y avoir droit |
| Kill aura, reach, speed (triche en combat) | **À installer :** un anticheat. **Grim** est gratuit et reconnu |
| Grief (casser ou voler les constructions des autres) | **À installer :** un plugin de protection de terrain (GriefPrevention ou HuskClaims) et **CoreProtect**, qui enregistre chaque bloc et chaque coffre modifié et permet d'annuler un grief en une commande |
| Camper l'arrivée des joueurs | Déjà en place : pas de PvP sur les îles des campus |
| Lave, eau, pistons ou TNT envoyés dans une île depuis l'extérieur | **Nouveau :** bloqué |
| Insultes, spam | Déjà en place : anti-flood, `/report`, mute, ban (rapport 9) |

Pour les plugins à installer, je n'ai pas réécrit ce qui existe déjà : ces trois-là sont utilisés par des milliers de
serveurs et bien plus sûrs qu'un code fait maison. En production, `preflight.py` prévient s'ils manquent.

## Décision : PvP ouvert

Le PvP reste ouvert partout en survival, sauf sur les îles des campus, où il est interdit pour qu'on ne puisse pas
attaquer les joueurs à leur arrivée. Pas de système de combat « sur accord » : c'est un survival, se battre
fait partie du jeu. La protection contre le grief (pillage, destruction) repose sur le plugin de protection de
terrain et CoreProtect.

## Ce que tu dois faire

1. Sur ton Mac (et plus tard sur le VPS), applique les réglages Paper recommandés :
   ```bash
   python3 -I scripts/game_hardening.py            # montre ce qui va changer
   python3 -I scripts/game_hardening.py --apply    # applique (une copie .bak de chaque fichier est gardée)
   ```
   Si une ligne dit `not found`, Paper a renommé ce réglage dans ta version : envoie-moi la ligne.
2. Télécharge et mets dans `survival/plugins/`, depuis leurs pages officielles (Modrinth ou Hangar) :
   **CoreProtect**, **GriefPrevention** (ou HuskClaims) et **Grim**.
3. Recompile et recopie le plugin YnovCampus, puis redémarre.
4. Sur le VPS, relance `sudo bash deploy/harden-vps.sh` pour les nouvelles protections réseau.

## Ce qui a été testé

- Le script de réglages, sur des fichiers Paper d'exemple : bonnes valeurs corrigées, commentaires et fins de
  ligne gardés, copie de sauvegarde créée. Intégré à `preflight.py`, qui bloque le démarrage en production si un
  réglage « exploit » est dangereux.
- Les 12 réglages réseau du système existent bien sous Linux (vérifié sous Ubuntu).
- Plugin : vérification de syntaxe ; les 8 séries de tests passent.
- **Pas encore testé dans un vrai serveur Paper**, en particulier les noms exacts des réglages de Paper 26.3.
