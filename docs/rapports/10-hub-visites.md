# 10. /hub et /visit : voyager entre les îles de campus

**Branche :** `feature/hub-visit`

## L'idée

En survival, chaque campus a son île de départ. Maintenant :
- `/hub` ramène sur l'île de **son** campus ;
- `/visit <campus>` (ou `/visiter`) emmène sur l'île d'un autre campus, par exemple `/visit lyon`. Sans
  argument, la commande liste les campus.

Dans le lobby, ces commandes rappellent d'utiliser `/play`.

## Les règles (pour que ça ne serve pas à tricher)

| Règle | Pourquoi |
|---|---|
| Une téléportation toutes les 5 minutes | Sinon `/hub` remplace les déplacements et sert à fuir n'importe quoi |
| 5 secondes sans bouger avant de partir ; bouger ou prendre des dégâts annule | On ne s'échappe pas d'un combat, d'une chute ou d'un monstre |
| Refusée pendant 15 s après avoir frappé ou été frappé par un joueur, même après une reconnexion | Pas de fuite en plein PvP |
| Pas de PvP sur les îles de campus | Personne ne peut attendre les arrivants pour les tuer |

Si la téléportation est annulée, le délai de 5 minutes n'est pas consommé. Les modérateurs (`ynov.mod`) n'ont ni
délai ni blocage de combat. Les îles restent protégées : un visiteur ne peut rien y casser ni construire.

## Réglages (`config.yml`)

```yaml
travel:
  cooldown-seconds: 300
  warmup-seconds: 5
  combat-seconds: 15
  no-pvp-on-islands: true
```

## Ce que tu dois faire

Recompiler et recopier le jar. Les îles doivent avoir été posées (`/campus paste <id>`) pour que les joueurs
arrivent au bon endroit.

## Ce qui a été testé

La limite de fréquence réutilise le code testé au rapport 9. Le reste (téléportation, annulation, PvP) dépend du
serveur : **pas encore testé dans un vrai serveur Paper**. À essayer : `/hub`, bouger pendant le décompte, puis
`/visit` vers un autre campus.
