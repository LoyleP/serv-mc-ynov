# 13. Page de statistiques publique

**Branche :** `feature/stats-page`

## L'idée

Une page web publique (par exemple `https://stats.ton-domaine.fr`) qui montre :
- le classement général des campus de la saison, avec le nombre de joueurs par campus ;
- l'événement inter-campus en cours et son classement.

Elle se met à jour toute seule toutes les 5 minutes. Pratique pour la partager sur le Discord ou les réseaux des
campus. Elle s'adapte au téléphone et au mode sombre.

## Comment ça marche (simplement)

1. Toutes les 5 minutes, le serveur survival écrit un petit fichier `stats.json` avec les chiffres.
2. Un serveur web (Caddy) affiche la page, qui lit ce fichier.

Le serveur web ne parle **jamais** au jeu ni à la base de données : il ne fait que lire un fichier. Même si
quelqu'un attaquait la page, il ne pourrait atteindre ni le jeu ni les données des joueurs.

## Sécurité et vie privée

- **Aucun pseudo de joueur par défaut**, seulement des chiffres par campus. Pour afficher le top 10 des joueurs :
  `include-player-names: true` dans la section `stats-page:` du `config.yml` du survival. **Préviens les joueurs
  avant** : leurs pseudos deviennent publics.
- **HTTPS automatique** : Caddy obtient et renouvelle le certificat tout seul.
- **Protections du navigateur** : la page refuse tout script venant d'ailleurs et ne peut pas être affichée
  dans le cadre d'un autre site. Elle n'utilise ni cookie ni pisteur.
- Le texte du fichier n'est jamais interprété comme du code dans la page : un nom de campus piégé s'afficherait
  tel quel.
- Le jeu reste dans sa « bulle » systemd : il a juste le droit d'écrire dans le dossier des statistiques.

## Ce que tu dois faire (sur le VPS)

1. Chez ton fournisseur de nom de domaine, crée une entrée **A** (par exemple `stats`) qui pointe vers l'adresse
   IP du VPS.
2. Sur le VPS, après `install-services.sh` :
   ```bash
   cd /opt/ynov/serv-mc-ynov && git pull
   sudo bash deploy/install-web.sh stats.ton-domaine.fr
   sudo systemctl restart ynov@survival
   ```
3. Ouvre `https://stats.ton-domaine.fr`. Les chiffres apparaissent environ 20 secondes après le redémarrage.

Le script installe Caddy, ouvre les ports 80 et 443 du pare-feu et active les statistiques dans la config du
survival. Pour mettre la page à jour après un `git pull`, relance simplement le script.

## Voir la page sur ton ordinateur

Le dossier `web/` contient des données d'exemple (`stats.json`) :
```bash
python3 -m http.server 8000 --bind 127.0.0.1 --directory web
```
puis ouvre http://127.0.0.1:8000.

## Ce qui a été testé

- 10 tests automatiques : fichier de données correct, caractères dangereux neutralisés, pas de pseudos par
  défaut, écriture du fichier sans jamais laisser de version à moitié écrite.
- La page affichée dans un navigateur avec les données d'exemple, sans erreur.
- La configuration systemd revérifiée (`systemd-analyze verify`) et le script d'installation relu.
- **Pas encore testé sur le vrai VPS** (Caddy, certificat, nom de domaine).
