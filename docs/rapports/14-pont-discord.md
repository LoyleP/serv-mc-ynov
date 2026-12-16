# 14. Pont Discord

**Branche :** `feature/discord-bridge`

## L'idée

Le serveur poste automatiquement dans un salon Discord :
- **les morts de boss** : « ⚔️ **Alice** (Lyon) a vaincu l'Ender Dragon ! » (Ender Dragon, Wither, Warden, Gardien
  ancien) ;
- **les événements inter-campus** : l'annonce du début (objectif, date de fin) puis les résultats.

**Le chat n'est jamais relayé**, comme décidé.

## Sécurité

- L'adresse du webhook est un **secret** : quiconque la connaît peut poster dans le salon. Elle se range dans
  `/etc/ynov/secrets.env`, jamais dans `config.yml` ni dans git, et n'apparaît jamais dans les logs.
- Le plugin n'accepte qu'une vraie adresse de webhook Discord en HTTPS. Une adresse vers un autre site est
  refusée, pour que le serveur ne puisse pas être détourné vers un autre site.
- **Personne ne peut être notifié** : pas de `@everyone`, `@here` ni de mention, même si un titre en contient.
- Les noms et titres sont affichés tels quels : impossible d'y glisser du gras, un lien ou une fausse mention.
- **Anti-spam** : un message toutes les 2,5 secondes au maximum (la limite de Discord), file d'attente limitée à
  50 messages. Un même joueur ne déclenche qu'un message par type de boss toutes les 10 minutes, pour qu'on ne
  puisse pas inonder le salon en invoquant des Wardens en boucle.
- Discord lent ou en panne ? Le jeu n'est jamais ralenti : l'envoi se fait à part. Si le webhook est supprimé
  côté Discord, le plugin s'arrête de lui-même d'envoyer.

## Ce que tu dois faire

1. Sur Discord : paramètres du salon > **Intégrations** > **Webhooks** > **Nouveau webhook** > **Copier l'URL**.
2. Sur le VPS :
   ```bash
   sudo nano /etc/ynov/secrets.env
   ```
   Ajoute la ligne `YNOV_DISCORD_WEBHOOK=` suivie de l'URL copiée, enregistre, puis :
   ```bash
   sudo systemctl restart ynov@survival
   ```
   Le log doit afficher `Discord: boss kills and events will be posted`.
3. Pour couper l'un ou l'autre : `discord.boss-kills` ou `discord.events` à `false` dans `config.yml` du survival.

Si l'URL fuit (capture d'écran, message...) : supprime le webhook sur Discord, crée-en un autre et remplace la
ligne.

## Ce qui a été testé

17 tests automatiques :
- les adresses refusées : HTTP, autre site, faux domaine, mauvais chemin ;
- l'URL n'apparaît jamais dans les logs ;
- les caractères spéciaux sont neutralisés et les mentions bloquées ;
- avec un faux serveur Discord local : nouvel essai après « trop de requêtes », et une rafale de messages ne bloque
  rien.

**Pas encore testé avec un vrai salon Discord** : fais un essai avec un événement de 10 minutes (rapport 12).
