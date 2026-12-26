# Boutique globale et Ycoins : préparation

Statut : **conception, rien n'est codé**. Ce document fixe ce qu'on construit avant d'écrire le code.
Les prix viennent du tableur « Global shop price list » et sont recopiés dans
`plugin-src/ynov-campus/src/main/resources/shop.yml`.

## 1. Ce que voit le joueur

- Une monnaie, les **Ycoins (YC)**. `/solde` affiche le sien, `/pay <joueur> <montant>` en donne.
- Au centre du monde (x 16, z -116, à mi-chemin de tous les campus), une allée de **6 vendeurs** :
  Construction, Nourriture et agriculture, Minerais et ressources, Outils combat et redstone, Spécial, Revente.
- Clic droit sur un vendeur : un menu de coffre s'ouvre (pas l'écran d'échange des villageois, qui ne marche
  qu'avec des émeraudes). Chaque objet affiche son prix d'achat et de revente, twists compris.
  - clic gauche : acheter le lot (ex. 16 pains) ; Maj + clic gauche : 4 lots
  - clic droit : revendre le lot ; Maj + clic droit : tout ce que j'en ai
  - vendeur Revente : un bouton « tout vendre » qui rachète tout ce qui a un prix de revente
- Un panneau « Cours du jour » à l'entrée : diamant, émeraude, débris antiques, et l'offre du jour.

## 2. Gagner des YC

| Source | Montant de départ | Remarque |
|---|---|---|
| Bonus de bienvenue | 100 YC | une fois, au premier choix de campus |
| Revente à la boutique | voir tableur | la source principale |
| Quêtes du jour | 20 à 60 YC par quête | en plus des points de campus actuels |
| Temps de jeu | 10 YC par heure active | les joueurs AFK ne gagnent rien (rapport 20) |
| Événement inter-campus | 150 YC à chaque joueur du campus gagnant | |
| Entre joueurs | `/pay` | pas de frais |

## 3. Les twists (volontairement pas tout à fait justes)

| Twist | Règle exacte |
|---|---|
| Offre du jour | À minuit (heure de Paris), un objet achetable tiré au sort : −40 %. Le tirage utilise la date comme graine : le même jour donne le même objet, même après un redémarrage. |
| Cours du jour | Objets `daily-rate` : prix × (1 + x), x entre −30 % et +30 %, tiré à minuit avec la date comme graine. |
| Marché saturé | Objets `saturates` : chaque lot revendu par n'importe qui baisse la revente de 2 %, plancher −50 %. Compteur remis à zéro à minuit. |
| Heure dorée | 21 h–22 h : revente +25 %, fioles d'expérience −25 %. |
| Spécialité de campus | −25 % sur l'objet de son campus (14 objets, un par campus). |
| Coup de pouce | Le lundi, le campus dernier au classement de la semaine passée a −15 % sur tous ses achats pour la semaine. |
| Taxe du leader | Le campus premier paie +10 % sur ses achats pour la semaine. |
| Stock limité | Totem : 3 par semaine pour tout le serveur, remis à zéro le lundi à minuit. |
| Tirage au sort | Boîte mystère (5 par jour et par joueur) et disque de musique au hasard. |

Les remises se multiplient (spécialité × coup de pouce × offre du jour), et le prix est arrondi à l'entier supérieur,
minimum 1 YC. La revente n'est jamais au-dessus de 80 % du prix d'achat du moment, pour qu'aucun cumul ne permette
d'acheter pour revendre plus cher.

## 4. Les vendeurs

- `/shop vendor <stand>` (admin) : fait apparaître un villageois à sa position, avec le nom du stand et un métier
  assorti. Il est marqué (donnée cachée `ynov:stall`), sans IA, invulnérable, silencieux, non poussable,
  impossible à attacher, à renommer ou à transformer (foudre, zombie), et il reste après un redémarrage.
- `/shop remove` (admin) : supprime le vendeur que l'on regarde.
- `/shop reload` (admin) : relit `shop.yml`.
- La zone de la boutique est protégée comme un spawn de campus.

## 5. Données

Base du plugin (SQLite sur Nitroserv, MariaDB possible), trois tables :

- `balances(uuid, coins)` : le solde, entier.
- `transactions(id, uuid, kind, item, amount, coins, at)` : chaque achat, vente, paiement ou gain. Sert à
  l'historique, aux litiges et au compteur « marché saturé ».
- `shop_limits(item, scope, period, used)` : totems de la semaine, boîtes mystère du jour.

Un achat se fait en une seule transaction de base : vérifier le solde, débiter, noter, puis donner l'objet. Si
l'inventaire est plein, rien n'est débité. Un clic pendant qu'un autre est en cours est ignoré (pas de duplication
par clics rapides). Les montants restent des entiers.

## 6. Tests prévus

- Tests unitaires (sans Minecraft) : calcul des prix avec tous les twists, cumul des remises, plafond de revente,
  graine du jour, saturation, limites.
- Bot sur la copie locale du monde : acheter, revendre, « tout vendre », solde insuffisant, inventaire plein,
  `/pay`, clics rapides.
- Puis Nitroserv, après accord pour le redémarrage.

## 7. Ordre de travail

1. Solde, `/solde`, `/pay`, bonus de bienvenue (petit, utile tout de suite).
2. Calcul des prix et twists, avec tests.
3. Vendeurs et menus.
4. Gains : quêtes, temps de jeu, événements.
5. Panneau « Cours du jour ».

## 8. Décisions (19/12/2026)

1. **Monnaie** : les Ycoins, abrégés YC.
2. **Béton au choix** : un sous-menu des 16 couleurs, au même prix.
3. **Boîte mystère** : on la garde généreuse (~125 YC de valeur moyenne pour 100 YC), limitée à 5 par jour.
4. **Montants des gains** (section 2) : on part de ceux-là et on les ajuste après une semaine de jeu, d'après l'historique.
5. **Revente des objets de boutique** : autorisée, avec le plafond de 80 % du prix d'achat du moment.
