# 8. Lancement sur le VPS OVHcloud

**Branche :** `feature/linux-deploy`

## L'idée

`scripts/servers.sh` ne marche que sur ton Mac. Sur le VPS (Linux), les trois serveurs tournent maintenant comme
des **services systemd**, le gestionnaire de services de Linux :
- ils démarrent tout seuls quand le VPS redémarre ;
- ils redémarrent tout seuls après un crash. Après 3 crashs en 10 minutes, ils restent arrêtés pour qu'on regarde
  les logs ;
- chaque serveur tourne dans un « bac à sable » : il ne peut écrire que dans le dossier du projet, ne peut pas
  devenir administrateur et ne voit pas le reste du système. Même si un plugin avait une faille, l'attaquant
  resterait coincé dans ce dossier. Score de sécurité systemd : 3,0 (« OK », plus bas = plus sûr) ;
- avant chaque démarrage, `sync.py` puis le contrôle de sécurité (`preflight.py`) sont lancés. Si un contrôle
  échoue, rien ne démarre.

Le script d'installation fait aussi ce qui était à faire à la main : installer Java 25 et MariaDB, créer la base
avec un mot de passe aléatoire, générer le secret Velocity et le recopier partout, mettre le plugin sur MariaDB,
programmer la sauvegarde quotidienne.

## Les étapes, dans l'ordre

Il te faut un VPS sous **Debian 12 ou plus récent, ou Ubuntu 24.04 ou plus récent**. Choisis-le à la commande chez
OVH. Pour 200 joueurs, vise **16 Go de RAM** (12 Go au minimum).

**1. Sur ton Mac : ta clé SSH.**
```sh
ssh-keygen -t ed25519            # si tu n'as pas encore de clé
ssh-copy-id debian@IP_DU_VPS     # "ubuntu@" sur Ubuntu
```

**2. Sur le VPS : sécuriser la machine.**
```sh
ssh debian@IP_DU_VPS
sudo apt-get install -y git
sudo git clone https://github.com/LoyleP/serv-mc-ynov /tmp/ynov-setup
sudo bash /tmp/ynov-setup/deploy/harden-vps.sh
```
Ce script crée l'utilisateur `minecraft`, ouvre seulement SSH et le port 25565 dans le pare-feu, et n'autorise plus
que la connexion SSH par clé. **Garde ta session ouverte** et vérifie que tu peux te reconnecter dans un autre
terminal avant de la fermer.

**3. Sur le VPS : récupérer le projet.**
```sh
sudo git clone https://github.com/LoyleP/serv-mc-ynov /opt/ynov/serv-mc-ynov
```

**4. Depuis ton Mac : envoyer les serveurs.** Ils ne sont pas dans git : jars, mondes, configs. Ne copie ni le
JDK macOS (`tools/`) ni la base locale (`db/`).
```sh
cd ~/chemin/vers/serv-mc-ynov
scripts/servers.sh stop
rsync -av --exclude 'logs/' --exclude 'cache/' velocity lobby survival shared debian@IP_DU_VPS:/tmp/ynov-servers/
ssh debian@IP_DU_VPS 'sudo cp -a /tmp/ynov-servers/. /opt/ynov/serv-mc-ynov/ && sudo rm -rf /tmp/ynov-servers'
```
Les jars de lancement doivent s'appeler `velocity.jar` (dans `velocity/`) et `paper.jar` (dans `lobby/` et
`survival/`). Sinon, change `JAR=` dans `/etc/ynov/*.env` après l'étape 5.

**5. Sur le VPS : installer les services.**
```sh
sudo bash /opt/ynov/serv-mc-ynov/deploy/install-services.sh
```

**6. Régler avant le premier démarrage.**
- `sudo nano /etc/ynov/survival.env` : la mémoire (`-Xms8G -Xmx8G` par défaut). Sur 16 Go, mets 10G.
- Si tu actives la vérification étudiant : `sudo nano /etc/ynov/secrets.env` et remplis `YNOV_SMTP_PASSWORD`.
- `survival/server.properties` : `max-players=250`, `view-distance=8`, `simulation-distance=6`.

**7. Démarrer.**
```sh
sudo systemctl start ynov.target
sudo journalctl -u ynov-prepare            # résultat du contrôle de sécurité
sudo journalctl -u ynov@survival -f        # logs en direct (Ctrl+C pour quitter)
```
Connecte-toi avec Minecraft sur `IP_DU_VPS` (port 25565).

## Au quotidien

| Je veux... | Commande |
|---|---|
| Tout démarrer / arrêter / redémarrer | `sudo systemctl start` / `stop` / `restart ynov.target` |
| Redémarrer un seul serveur | `sudo systemctl restart ynov@survival` |
| Voir l'état | `systemctl status 'ynov*'` |
| Voir les logs | `sudo journalctl -u ynov@lobby -f` |
| Taper une commande console | `sudo -u minecraft /opt/ynov/serv-mc-ynov/deploy/console.sh survival "say Bonjour"` |
| Sauvegarder maintenant | `sudo systemctl start ynov-backup` (archives dans `/opt/ynov/backups`) |
| Voir la prochaine sauvegarde | `systemctl list-timers ynov-backup.timer` |
| Mettre à jour le code | `sudo -u minecraft git -C /opt/ynov/serv-mc-ynov pull`, puis `sudo systemctl restart ynov.target` |

## Ce qui a été testé

Dans une Ubuntu sur ma machine (WSL), sans rien installer :
- les fichiers systemd sont valides (`systemd-analyze verify`), avec un score de sécurité de 3,0 ;
- `console.sh` transmet la commande sans l'exécuter (un texte piégé reste du texte) et refuse un serveur inconnu ;
- `backup.sh` crée l'archive (lisible seulement par son propriétaire), envoie `save-off`, `save-all` puis
  `save-on` aux serveurs, garde seulement les N dernières archives, et la base restaurée depuis l'archive est
  intacte ;
- la partie de `install-services.sh` qui modifie les configs (secret Velocity, `server-ip`, base MariaDB) donne un
  résultat accepté par le contrôle de sécurité, et une deuxième exécution ne change plus rien.

**Pas testé :** l'installation complète sur un vrai VPS (Java, MariaDB, démarrage des serveurs). Ce sera la
première fois sur le serveur OVH : garde ce rapport ouvert et lis les logs à chaque étape.
