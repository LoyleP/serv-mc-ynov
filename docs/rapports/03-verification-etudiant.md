# 3. Vérification étudiant Ynov

**Branche :** `feature/student-verification`

## Le problème

La whitelist est remplie à la main. Avec tous les Ynov de France, c'est intenable, et rien ne prouve qu'un joueur
est vraiment étudiant.

## Comment ça marche pour le joueur

1. Il se connecte : il arrive dans le lobby (plus besoin d'être dans la whitelist).
2. Le serveur lui demande de taper `/verify prenom.nom@ynov.com`.
3. Il reçoit un code à 6 chiffres sur son mail Ynov et tape `/verify 123456`.
4. C'est validé : le menu des campus s'ouvre, il peut jouer.

Tant qu'il n'est pas vérifié, il ne peut **pas** parler dans le chat, choisir un campus ni aller en survival.
Une fois vérifié, c'est définitif : il n'a plus rien à faire aux connexions suivantes.

## Protections intégrées

- **Seules les adresses Ynov** sont acceptées (domaines réglables dans `allowed-domains`).
- **Une adresse = un seul compte Minecraft.** Impossible de vérifier dix comptes avec la même adresse.
- **Codes à usage unique**, valables 15 minutes, annulés après 5 erreurs : impossible de deviner un code.
- **Anti-spam des boîtes mail :** 1 code par minute et 3 par heure maximum par joueur, 3 par heure par adresse
  (personne ne peut inonder la boîte d'un étudiant), 20 par minute pour tout le serveur.
- **Vie privée (RGPD) :** la base ne garde pas l'adresse mail, seulement une empreinte (hash) qui sert à repérer
  les doublons. Même si la base fuitait, les adresses ne seraient pas lisibles.
- **Mail envoyé de façon chiffrée (TLS)**, avec vérification du certificat du serveur mail. Le mot de passe mail
  n'est jamais envoyé sans chiffrement.

## Commandes admin

- `/campus verify <joueur>` : valide un joueur à la main (prof, invité, problème de mail).
- `/campus unverify <joueur>` : retire la validation ; son adresse peut resservir.

Les deux sont tracées dans les logs (`[audit]`).

## Pour l'activer

C'est **désactivé par défaut** pour ne rien casser chez toi. Pour l'activer :

1. **Un compte mail d'envoi.** Par exemple une adresse OVH (fournie avec beaucoup d'offres) ou Brevo (offre gratuite
   limitée par jour). Note le serveur SMTP, le port, l'identifiant et le mot de passe.
2. Dans `lobby/plugins/YnovCampus/config.yml` **et** `survival/plugins/YnovCampus/config.yml` :
   ```yaml
   verification:
     enabled: true
     allowed-domains: ["ynov.com"]
   ```
3. Dans la config du **lobby** seulement, remplis la partie `smtp` (`host`, `port`, `tls`, `user`, `from`). Mets
   le mot de passe dans la variable d'environnement `YNOV_SMTP_PASSWORD` plutôt que dans le fichier.
4. Dans `lobby/server.properties` et `survival/server.properties` : `white-list=false`. Le contrôle de démarrage
   l'accepte quand la vérification est active.
5. Recompile le plugin, redémarre, et teste avec ton propre compte : `/verify ton.adresse@ynov.com`.

**À vérifier avant le lancement :** le domaine exact des adresses étudiantes (`ynov.com` ou autre) et que les
mails n'arrivent pas en spam.

## Ce qui a été testé

- 23 tests automatiques (`plugin-src/ynov-campus/test.sh`) : codes, expiration, erreurs, limites anti-spam,
  adresses piégées, envoi du mail à un faux serveur, refus d'envoyer le mot de passe sans chiffrement. Tous passent.
- Le contrôle de démarrage et `sync.py` (bot vérifié en mode test) ont été testés sur de fausses configurations.
- **Pas encore testé :** le plugin complet dans un vrai serveur Paper (pas de Paper 26.3 sur ma machine), et
  l'envoi via un vrai serveur mail. À faire de ton côté avec les étapes ci-dessus.
