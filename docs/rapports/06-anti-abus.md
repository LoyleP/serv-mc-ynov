# 6. Anti-abus : chat, places occupées, accès au survival

**Branche :** `feature/anti-abuse`

## Ce qui a changé

**1. Anti-flood du chat.** Avec 200 personnes, un seul joueur qui spamme (ou une macro) rend le chat illisible.
- Plus de 5 messages en 10 secondes : le joueur est rendu muet 30 secondes. Se déconnecter puis revenir ne lève
  pas la sanction.
- Le même message envoyé plus de 2 fois en 30 secondes est bloqué (majuscules et espaces ignorés).
- Les admins ne sont pas limités. Chaque mise en sourdine est notée dans les logs.

**2. Pas de place occupée par des inconnus.** Avec la vérification étudiant, n'importe qui avec un compte Minecraft
peut entrer dans le lobby. Un joueur qui ne s'est pas vérifié au bout de **10 minutes** est expulsé (il peut
revenir), pour qu'on ne puisse pas remplir le serveur avec des comptes qui attendent.

**3. Le survival « ferme en cas de doute ».** Quand un joueur arrive en survival sans en avoir le droit (pas de
campus ou pas vérifié), il est renvoyé au lobby. Si ce renvoi échoue (lobby éteint, message perdu), il est
maintenant **expulsé au bout de 5 secondes** au lieu de rester jouer.

## Réglages (`config.yml`)

```yaml
verification:
  kick-unverified-after-minutes: 10   # 0 = jamais
anti-abuse:
  chat:
    max-messages: 5
    window-seconds: 10
    mute-seconds: 30
    max-repeats: 2
    repeat-window-seconds: 30
```

## Ce que tu dois faire

Recompiler et recopier le jar. Pour essayer : envoie 6 messages très vite dans le chat avec un compte non admin,
tu dois être rendu muet.

## Ce qui a été testé

11 tests automatiques sur l'anti-flood (`test.sh`). L'expulsion et le renvoi n'ont pas pu être testés sans vrai
serveur.

## Recommandé en plus (plugins externes, à installer toi-même)

- **CoreProtect** : garde l'historique de chaque bloc posé ou cassé et permet d'annuler les dégâts d'un
  griefer. Indispensable avec 200 joueurs.
- Un plugin de **zones protégées** (claims) pour que chacun protège sa base.
