# Guide d’utilisation de Lockdown Chat

Par Abdullah sm · Serveur 0.14.0, avec l’application pour téléphone · 1er janvier 2027

Lockdown Chat permet à un quartier de continuer à se parler quand Internet est coupé. Un ordinateur de la maison fait tourner le serveur, les téléphones proches s’y connectent par Wi-Fi, et les ordinateurs se relient entre eux pour former un seul réseau.

**Par où commencer**

- Vous avez un ordinateur et voulez faire tourner le serveur : section 2.
- Vous voulez seulement discuter depuis votre téléphone : section 6. Pour discuter depuis un ordinateur : la dernière partie de la section 6.
- Vous avez besoin d’aide, ou pouvez en donner : la partie sur les demandes d’aide et de secours, dans la section 6.
- Vous voulez relier plusieurs maisons : sections 9 et 10.
- Quelque chose ne fonctionne pas : section 12.

## Sommaire

- [1. Ce qui fonctionne aujourd’hui](#1-ce-qui-fonctionne-aujourdhui)
- [2. Premier démarrage en cinq étapes](#2-premier-démarrage-en-cinq-étapes)
- [3. Faire tourner le serveur sur un ordinateur](#3-faire-tourner-le-serveur-sur-un-ordinateur)
- [4. La page de gestion : toutes les options](#4-la-page-de-gestion-toutes-les-options)
- [5. Quelle technologie utiliser](#5-quelle-technologie-utiliser)
- [6. Discuter depuis le navigateur d’un téléphone (iPhone et Android)](#6-discuter-depuis-le-navigateur-dun-téléphone-iphone-et-android)
- [7. L’application pour téléphone](#7-lapplication-pour-téléphone)
- [8. Appels](#8-appels)
- [9. Relier les ordinateurs d’un quartier](#9-relier-les-ordinateurs-dun-quartier)
- [10. Brancher des amplificateurs de portée à l’ordinateur et au routeur](#10-brancher-des-amplificateurs-de-portée-à-lordinateur-et-au-routeur)
- [11. Se préparer à une coupure de courant et d’Internet](#11-se-préparer-à-une-coupure-de-courant-et-dinternet)
- [12. Résoudre les problèmes](#12-résoudre-les-problèmes)
- [13. Confidentialité et sécurité](#13-confidentialité-et-sécurité)
- [14. Limites et options avancées](#14-limites-et-options-avancées)

## 1. Ce qui fonctionne aujourd’hui

Le logiciel en est à ses débuts. Ce tableau montre ce sur quoi vous pouvez compter et ce qui reste à tester, pour que vous ne le découvriez pas pendant une coupure.

| Fonction | État dans cette version |
|---|---|
| Serveur, et discussion depuis le navigateur d’un téléphone | Fonctionne. Il a tourné sur un vrai PC Windows dans plusieurs versions entre la 0.3.2 et la 0.5.1. Avec la 0.5.1, deux navigateurs de ce PC ont échangé des messages et les anciens messages ont été conservés. La version 0.6.0 a aussi tourné sur ce PC, et les données de la 0.5.1 ont été conservées. La version 0.7.0 a été essayée sur ce PC avec des données de test de la 0.6.0 : les membres et les messages privés ont été conservés après le chiffrement et après un redémarrage, et le code de récupération a ouvert les données. La version 0.8.0 a été essayée sous Linux et sur ce PC avec des données de test de la 0.7.0 : les membres et les messages ont été conservés, et une demande de secours est allée jusqu’à son terme. La version 0.12.0 a été essayée sous Linux, aussi avec 50 serveurs et 500 téléphones simulés sur un seul ordinateur, et mise à jour depuis la 0.6.0 avec des données de test. Le propriétaire du projet a essayé la 0.12.0 sur ses propres appareils et la 0.13.0 sur un vrai PC Windows, et indique que les deux fonctionnent. Ce retour est général : il ne confirme pas chaque fonction. La version 0.13.0 ajoute les rapports de problèmes. Un vrai téléphone s’est connecté à la 0.3.2 par le routeur. Pas encore essayé sur un vrai Mac, dans Safari, ni pendant une vraie coupure d’Internet |
| Téléphones qui trouvent le serveur tout seuls, et adresse fixe en `.local` | Réalisé. Essayé entre des réseaux simulés sous Linux. L’adresse fixe s’est ouverte sur un vrai PC Windows, depuis ce même PC. Pas essayé depuis un vrai téléphone |
| Messages depuis un ordinateur, avec Lockdown Chat pour Windows | Publié pour la première fois avec la version 0.13.0. Un programme à part, pour Windows seulement à ce jour. Essayé sous Linux entre des ordinateurs simulés avec un micro et une caméra imités, et le programme Windows sous Wine. Le propriétaire du projet a essayé la 0.12.0 sur ses propres appareils et la 0.13.0 sur un vrai PC Windows, et indique que les deux fonctionnent. Ce retour est général : il ne confirme pas chaque fonction, comme les appels ou le Bluetooth. La version 0.13.0 ajoute les rapports de problèmes. La dernière partie de la section 6 donne les détails |
| Langues | Anglais, arabe et français, nouveau dans la version 0.14.0 du serveur et de Lockdown Chat pour Windows, et dans l’application Android 0.10.0. Les programmes suivent la langue de votre appareil, et vous pouvez en choisir une autre. Essayées dans un navigateur, dans le simulateur d’iPhone et dans des tests des écrans Android, pas encore sur de vrais téléphones |
| Rapports de problèmes | Nouveau dans la version 0.13.0 du serveur et de Lockdown Chat pour Windows, et dans l’application Android 0.9.0. Un rapport envoyé à la main depuis l’application Android d’un vrai téléphone est arrivé au serveur 0.13.0 du propriétaire, puis à lockdown.chat. Depuis Lockdown Chat, les rapports n’ont été essayés qu’entre des ordinateurs simulés sous Linux. Un rapport après un vrai plantage n’a pas été essayé sur un vrai appareil |
| Verrouillage de la page de gestion | Nouveau dans le serveur 0.10.1, et désactivé tant que vous ne l’activez pas. Essayé dans un navigateur avec un lecteur d’empreintes simulé. Pas essayé avec le vrai Windows Hello ni Touch ID |
| Mise à jour du serveur sans Internet | Fonctionne. Essayée sous Linux entre deux serveurs, et sur un vrai PC Windows de la 0.5.0 à la 0.5.1 et de la 0.7.0 à la 0.8.0. Le fichier publié `lockdown-update-0.13.0.zip` a été essayé par-dessus la 0.6.0 sous Linux et sur un Windows simulé seulement. Pas essayée sur un Mac |
| Demandes d’aide et de secours | Nouveau dans le serveur 0.8.0, dans la page du navigateur. Essayées sur un vrai PC Windows et sur des serveurs reliés dans un seul ordinateur, pas dans un vrai quartier. Aussi dans l’application Android depuis la 0.5.0, essayées sur un émulateur |
| Liaison des serveurs d’un quartier | Fonctionne. Essayée dans une simulation de 50 serveurs et 500 personnes, pas dans un vrai quartier |
| Envoi de fichiers depuis le navigateur | Fonctionne, jusqu’à 25 Mo par fichier |
| Messages vocaux et Appuyer pour parler | L’application Android les enregistre, et la page du navigateur les lit. La voix en direct a été essayée entre deux émulateurs Android à travers le serveur, mais pas encore directement entre deux téléphones. Aucun résultat distinct sur un vrai téléphone à ce jour. Le navigateur ne peut pas enregistrer |
| Recherche de réseaux Wi-Fi et connexion depuis la page de gestion | La recherche a trouvé un réseau sur un vrai PC Windows. La connexion n’a été essayée qu’en simulation |
| Diffusion d’un réseau Wi-Fi depuis l’ordinateur | Réalisée. Essayée en simulation seulement |
| Bluetooth sur l’ordinateur | Réalisé. Essayé en simulation seulement |
| LoRa et radio bidirectionnelle | Réalisées pour des messages courts seulement, depuis l’ordinateur et depuis l’application Android, avec un appareil supplémentaire. Essayées avec des appareils imités, pas des vrais |
| Application Android | En développement. Ce guide décrit la version 0.10.0. Téléchargez-la depuis la [page Releases](https://github.com/Abdullahsm366/lockdown-chat/releases). Elle a été essayée sur un émulateur Android 15. Une version antérieure a fonctionné directement entre deux vrais téléphones. Le propriétaire du projet a essayé la 0.8.0 sur ses propres appareils et indique qu’elle fonctionne. Ce retour est général : il ne confirme pas chaque fonction. La version 0.9.0 ajoute les rapports de problèmes, et un rapport envoyé à la main depuis un vrai téléphone est arrivé. Le propriétaire indique que les messages, et les appels audio et vidéo par le serveur, ont fonctionné avec elle entre deux vrais téléphones. Rien d’autre dans la 0.9.0 n’a encore de résultat sur un vrai téléphone. La version 0.10.0 ajoute l’arabe et le français, et n’a pas encore de résultat sur un vrai téléphone |
| Mise à jour de l’application Android depuis le serveur | Réalisée. Essayée sur un émulateur Android 11 seulement |
| Moyens de connexion supplémentaires dans l’application Android | Réalisés, et désactivés tant que vous ne les activez pas. Certains ont été essayés entre deux émulateurs, et d’autres n’ont pas encore fonctionné entre deux appareils. La section 7 donne les détails |
| Application iPhone | Une version de test, la 0.6.0. Essayée dans le simulateur d’iPhone, sans résultat sur un vrai iPhone à ce jour. La page du navigateur est plus simple pour un iPhone |
| Appels audio et vidéo | Dans l’application Android et dans Lockdown Chat pour Windows, entre deux personnes sur le réseau du quartier. Un appel audio a été essayé sur l’émulateur, et 30 secondes de vidéo et de voix en dehors de lui. Le propriétaire du projet indique que les appels audio et vidéo par le serveur ont fonctionné entre deux vrais téléphones avec Android 0.9.0. La qualité du son et de l’image n’a pas été notée, et les appels sans serveur n’ont aucun résultat sur de vrais téléphones |

Aucun expert indépendant n’a examiné le chiffrement. Ne comptez pas sur ce seul logiciel si la divulgation de vos messages pouvait vous mettre en danger, vous ou d’autres personnes.

## 2. Premier démarrage en cinq étapes

Il vous faut un ordinateur, un routeur Wi-Fi (une box convient) et un téléphone. Le routeur n’a pas besoin d’Internet.

1. Connectez l’ordinateur au routeur, par câble si possible.
2. Lancez le programme du serveur (section 3). La page de gestion s’ouvre dans le navigateur.
3. Connectez le téléphone au même réseau Wi-Fi.
4. Avec l’appareil photo du téléphone, scannez le code sous **Ajouter un téléphone**.
5. Saisissez votre nom et touchez **Rejoindre**.

Refaites les étapes 3 à 5 sur un deuxième téléphone, puis envoyez un message de l’un à l’autre. S’il arrive, le serveur est prêt. Débranchez maintenant le routeur d’Internet et réessayez. C’est le test qui compte.

## 3. Faire tourner le serveur sur un ordinateur

Il y a deux programmes, et chacun fonctionne sans l’autre :

- **Lockdown Server** est le serveur de la maison. Il fonctionne sur tous les systèmes du tableau, et cette section lui est consacrée.
- **Lockdown Chat** sert à écrire aux gens depuis un ordinateur Windows. Son fichier est `lockdown-chat-windows.zip`. La dernière partie de la section 6 le décrit.

Lockdown Server est un seul fichier et ne demande aucune installation. Téléchargez le bon et décompressez-le avant de l’ouvrir.

| Ordinateur | Fichier |
|---|---|
| Windows 10 ou 11 | `lockdown-server-windows.zip` |
| Windows sur ARM | `lockdown-server-windows-arm.zip` |
| Mac avec puce Apple | `lockdown-server-mac-apple.tar.gz` |
| Mac avec puce Intel | `lockdown-server-mac-intel.tar.gz` |
| Linux | `lockdown-server-linux.tar.gz` |
| Raspberry Pi, 64 bits | `lockdown-server-raspberry64.tar.gz` |
| Raspberry Pi, 32 bits | `lockdown-server-raspberry32.tar.gz` |

Le système vous avertit au premier démarrage, car les fichiers ne sont pas signés avec un certificat de développeur. Avant de passer outre, vérifiez que le fichier vient de la page Releases de ce dépôt, et comparez sa somme de contrôle avec `SHA256SUMS.txt`.

### Windows

1. Faites un clic droit sur le fichier, choisissez **Extraire tout**, puis ouvrez le programme.
2. Si SmartScreen apparaît, choisissez **Informations complémentaires**, puis **Exécuter quand même**.
3. Quand le pare-feu demande, autorisez le programme sur les réseaux **privés**. Il peut redemander après chaque mise à jour que vous ouvrez depuis un nouveau dossier. Si les téléphones ne peuvent plus se connecter après une mise à jour, cherchez d’abord cette fenêtre.
4. La page de gestion s’ouvre dans le navigateur. Le programme lui-même n’a pas de fenêtre. C’est normal.

La première fois, le programme place un raccourci dans le menu Démarrer et un autre sur le bureau. Si vous les supprimez, ils ne reviennent pas.

Si Smart App Control (contrôle intelligent des applications) bloque le programme, aucun bouton ne permet de passer outre. [Microsoft indique](https://support.microsoft.com/en-us/topic/what-is-smart-app-control-285ea03d-fa88-4d56-882e-6698afdb7003) qu’on ne peut pas faire d’exception pour un seul programme. Vous pouvez seulement désactiver cette fonction dans l’application Sécurité Windows. Cela réduit la protection de l’ordinateur : utilisez donc un autre ordinateur si vous préférez la garder.

**Rendre le réseau privé.** Dans Windows 11 : Paramètres, Réseau et Internet, Wi-Fi, Gérer les réseaux connus, votre réseau, puis **Privé** sous Type de profil réseau ([les étapes de Microsoft](https://support.microsoft.com/en-us/kb/4043043)).

**Empêcher l’ordinateur de se mettre en veille.** Dans Windows 11 : Paramètres, Système, Alimentation et batterie, puis les délais d’écran et de veille. Quand l’ordinateur se met en veille, le serveur s’arrête. L’option décrite plus bas retient la veille d’inactivité à votre place, mais fermer un ordinateur portable peut toujours le mettre en veille.

### Mac

1. Double-cliquez sur l’archive pour la décompresser, puis ouvrez le programme.
2. Si macOS le bloque, ouvrez Réglages Système, puis Confidentialité et sécurité, descendez jusqu’à Sécurité et cliquez sur **Ouvrir quand même**. [Le bouton reste environ une heure](https://support.apple.com/guide/mac-help/open-a-mac-app-from-an-unidentified-developer-mh40616/mac) après votre essai d’ouverture du programme.
3. Saisissez le mot de passe de votre session. La page de gestion s’ouvre dans le navigateur.

Le programme tourne dans une fenêtre du Terminal. Laissez cette fenêtre ouverte.

### Linux et Raspberry Pi

```
tar xzf lockdown-server-linux.tar.gz
./lockdown-server-linux
```

La page de gestion s’ouvre dans le navigateur. Le serveur tourne dans le terminal : laissez-le donc ouvert. Pour l’arrêter, cliquez sur **Arrêter le serveur** dans la page de gestion, ou faites Ctrl+C dans le terminal.

Sur une machine sans écran, ajoutez `-no-browser`. Le code pour rejoindre apparaît alors dans le terminal lui-même.

### Ouverture, arrêt et démarrage automatique

- **Fermer la page n’arrête pas le serveur** sous Windows. Pour l’arrêter, cliquez sur **Arrêter le serveur** en haut de la page de gestion. Les messages restent enregistrés.
- **Pour rouvrir la page**, relancez le programme. Deux exemplaires ne tourneront pas ensemble. L’adresse de la page sur l’ordinateur du serveur est `http://localhost:7480/admin`, et depuis la version 0.10.1 le programme l’ouvre là au lieu de `127.0.0.1`.
- **Pour démarrer automatiquement :** activez **Démarrer avec l’ordinateur et le garder éveillé** sur la page **Réglages**, ou sur la ligne **Étape suivante** quand elle le propose. Cette option est désactivée au départ. Après une coupure de courant, le serveur démarre quand quelqu’un ouvre une session sur l’ordinateur, pas avant. Nous n’avons essayé cette option que sous Linux.
- **La page de gestion ne s’ouvre que sur l’ordinateur du serveur.** Aucun téléphone ne peut l’ouvrir. Pour en écarter aussi les autres personnes qui utilisent cet ordinateur, activez son verrouillage (section 4).

## 4. La page de gestion : toutes les options

<img src="images/fr/control-full.png" alt="La page Accueil" width="760">

Les noms et les réseaux Wi-Fi des images sont des exemples tirés d’un essai.

Le haut de la page montre le nom du serveur, le nombre de personnes connectées en ce moment, le nombre de messages en attente et le bouton **Arrêter le serveur**. En dessous se trouve un menu de sept pages :

| Page | Ce qu’on y trouve |
|---|---|
| **Accueil** | Le code pour ajouter des téléphones, quelques chiffres, et l’état des connexions et des membres |
| **Demandes** | Les demandes d’aide et de secours du quartier |
| **Membres** | Qui peut rejoindre, et le blocage d’une personne |
| **Connexions** | Câble, Wi-Fi, diffusion, Bluetooth, LoRa et radio bidirectionnelle |
| **Voisins** | La liaison des ordinateurs du quartier |
| **Sécurité** | Le verrouillage de cette page, le journal de sécurité, le registre des appels et des appareils, et le code de récupération |
| **Réglages** | Le nom, le démarrage, les mises à jour et le numéro de contrôle |

### Accueil

La ligne **Étape suivante** propose la chose la plus utile qui manque encore : connecter l’ordinateur à un réseau, scanner le code avec un téléphone, installer une version plus récente, garder le serveur en marche, noter le code de récupération sous Windows, ou relier l’ordinateur d’un voisin. Elle disparaît quand il ne manque rien.

**Ajouter un téléphone**

<img src="images/fr/panel-join-code.png" alt="Le code, avec un code d’accès exigé et le Wi-Fi enregistré" width="300"> <img src="images/fr/panel-more.png" alt="La fenêtre Autres moyens" width="300">

| Option | Ce qu’elle fait |
|---|---|
| Le code carré (QR) | Ouvre la messagerie sur un téléphone |
| L’adresse en dessous | Pour les personnes qui ne peuvent pas scanner. Elles la saisissent dans le navigateur du téléphone exactement comme affichée, avec `http://` |
| **Sur quel réseau sont les téléphones ?** | Apparaît quand l’ordinateur est sur plusieurs réseaux. Choisissez celui qu’utilisent les téléphones. Le code change avec lui |
| **Autres moyens** | Ouvre une fenêtre avec les trois options suivantes |
| L’adresse fixe, comme `http://lockdown-3fa2c1.local` | Reste la même quand les chiffres de l’adresse de l’ordinateur changent. Certains téléphones anciens ne peuvent pas l’ouvrir. Voyez la note sous le tableau |
| **Laisser le code connecter les téléphones à votre Wi-Fi** | Ouvrez cette option, saisissez le nom et le mot de passe du Wi-Fi du routeur, et cliquez sur **Enregistrer le Wi-Fi**. Deux codes apparaissent alors : le premier rejoint le réseau, le second ouvre la messagerie. Toute personne qui scanne le code peut lire le mot de passe : utilisez donc un réseau réservé au quartier, et non votre réseau privé |
| **Imprimer une affiche** | Une feuille avec le code et l’adresse, à poser sur la porte ou dans un lieu de rencontre |

**Mettez-vous d’accord sur une adresse dès le début.** Le navigateur traite l’adresse en chiffres et l’adresse fixe comme deux pages séparées, chacune avec son propre compte et ses messages. Gardez celle avec laquelle vous avez commencé, ou déplacez d’abord votre compte comme l’explique la section 6. Le code carré ouvre l’adresse en chiffres.

### Demandes

<img src="images/fr/panel-requests.png" alt="La page Demandes avec quatre demandes d’un essai" width="620">

Cette page est nouvelle dans la version 0.8.0. Elle montre les demandes d’aide et de secours ouvertes dans tout le quartier, la plus urgente en premier. Un point à côté de **Demandes** dans le menu signifie qu’une demande de secours ou médicale est ouverte. La section 6 explique comment on demande et comment on répond.

| Bouton | Ce qu’il fait |
|---|---|
| **Masquer** | Les téléphones connectés à votre serveur ne reçoivent plus cette demande. Le reste du quartier la voit toujours. Le bouton devient alors **Afficher**, qui la fait revenir |
| **Bloquer la personne** | Bloque l’auteur de la demande sur votre serveur, comme sur la page **Membres** |

- Seule la personne qui a demandé peut changer l’état d’une demande ou la terminer.
- Les masquages et les blocages sont notés dans le journal de sécurité.
- Une personne peut avoir 3 demandes ouvertes. Les personnes nouvelles sur le réseau se partagent un quota limité.
- Une fausse demande est possible. Une signature prouve qui l’a écrite, pas qu’elle est vraie. **Nouveau sur le réseau** à côté d’un nom signifie que la personne a rejoint depuis moins d’un jour.

### Membres

<img src="images/fr/panel-people.png" alt="La page Membres" width="620">

**Qui peut rejoindre ?**

| Choix | Quand il convient |
|---|---|
| **Toute personne sur le réseau** | Le réglage d’origine. Convient à un réseau ouvert à tout le quartier |
| **Seulement les personnes qui ont le code d’accès** | Pour un groupe connu. Le code compte 12 lettres et chiffres. Les personnes qui scannent le code QR n’ont pas besoin de le saisir |
| **Personne de nouveau. Les membres actuels restent** | Quand le groupe est au complet |

**Changer le code d’accès** annule l’ancien code et les affiches imprimées. Cela ne retire aucun membre.

Le code d’accès ne protège que cet ordinateur. Une personne qui a rejoint par l’ordinateur d’un voisin a aussi besoin du code de cet ordinateur, tandis que celles que vous avez déjà acceptées restent. Le **Salon public** est commun à tous les ordinateurs reliés : un seul ordinateur ouvert permet donc à ses membres d’y lire et d’y écrire. Si vous voulez un salon fermé, tous les ordinateurs doivent utiliser un code.

La liste montre les membres du quartier. Un point vert signifie que la personne est connectée à ce serveur en ce moment. Sinon, vous voyez quand elle a été vue pour la dernière fois. Un champ de recherche apparaît à partir de huit membres.

**Bloquer** arrête une personne sur ce serveur seulement. Elle peut toujours utiliser les autres serveurs. Le blocage change aussi le code d’accès : réimprimez donc l’affiche si vous exigez un code. Pour revenir en arrière, utilisez la liste **Bloqué sur ce serveur**. Si la personne a relié plusieurs ordinateurs à un seul compte, le blocage les couvre tous, et la page le dit avant que vous confirmiez.

### Connexions

<img src="images/fr/panel-wifi-found.png" alt="La page Connexions après une recherche de réseaux" width="620">

Chaque moyen de connexion occupe une ligne avec son état, comme **Fonctionne**, **Désactivé** ou **Nécessite un appareil**. Cliquez sur une ligne pour la configurer. Tous fonctionnent en même temps, et ce qui arrive par l’un repart par les autres : vous n’avez donc pas à choisir entre eux. Le câble ne demande aucun réglage.

Ce qui est disponible dépend du système :

| Possibilité | Windows | Linux | Mac |
|---|---|---|---|
| **Chercher des réseaux** | Oui. Windows 11 peut demander l’autorisation de localisation | Oui, avec NetworkManager | Non |
| Se connecter à un réseau | Oui | Oui, avec NetworkManager | En saisissant son nom |
| **Wi-Fi diffusé par l’ordinateur** | Si la carte prend en charge Wi-Fi Direct | Si la carte le prend en charge | Non |
| **Bluetooth** | S’il a le Bluetooth LE | S’il a BlueZ | Non |
| **LoRa** et **Radio bidirectionnelle** | Oui, avec un appareil supplémentaire | Oui, avec un appareil supplémentaire | Oui, avec un appareil supplémentaire |

**Wi-Fi**

1. Ouvrez la ligne **Wi-Fi** et cliquez sur **Chercher des réseaux**. Chaque réseau est affiché avec son signal et sa protection.
2. Cliquez sur **Se connecter** à côté d’un réseau, et saisissez son mot de passe s’il est demandé.
3. Pour un réseau masqué, cliquez sur **Se connecter à un réseau masqué, ou saisir son nom**.

Attention : rejoindre un autre réseau fait quitter à l’ordinateur son réseau actuel, ainsi qu’à tous les téléphones qui en dépendent. Rejoignez depuis les réglages du système les réseaux qui demandent un nom d’utilisateur, comme ceux des entreprises.

**Wi-Fi diffusé par l’ordinateur**

L’ordinateur devient lui-même un point Wi-Fi, sans routeur. Ouvrez la ligne, saisissez un nom de réseau et un mot de passe de 8 à 63 lettres ou chiffres sans accent, puis cliquez sur **Commencer la diffusion**. Le programme propose un nom qui contient celui du serveur, et toutes les personnes à portée le voient : changez-le si vous ne le souhaitez pas. Le code de la page **Accueil** passe ensuite de lui-même au nouveau réseau.

La portée est courte, car elle dépend de la carte de l’ordinateur. Utilisez ce moyen comme dépannage quand le routeur tombe en panne, pas pour couvrir un quartier. Cliquez sur **Arrêter la diffusion** pour y mettre fin.

**Bluetooth**

Activez l’interrupteur de la ligne **Bluetooth** pour que l’ordinateur échange des messages avec les téléphones proches qui ont l’application, même quand ils ne sont pas sur le Wi-Fi.

- Il est désactivé au départ. Le serveur se souvient de votre choix.
- Il transporte des messages, pas des fichiers ni des appels.
- Il sert 4 téléphones à la fois, puis passe aux autres.
- Il n’aide pas les personnes qui utilisent la page du navigateur.
- Si tout le monde peut rejoindre, l’application demande au propriétaire du téléphone avant de rejoindre votre quartier. Après son accord, son nom se propage aux serveurs du quartier. On ne vous demande rien, à vous : des téléphones peuvent rejoindre sans votre autorisation. Choisissez un code d’accès si vous ne le voulez pas.

**LoRa et radio bidirectionnelle**

<img src="images/fr/panel-radio.png" alt="La ligne LoRa, ouverte" width="620">

Elles portent en général plus loin que le Wi-Fi mais sont très lentes : elles ne transportent donc que des messages courts. Utilisez-les pour relier deux maisons que le Wi-Fi ne peut pas joindre. Chaque côté a besoin d’un appareil branché à l’ordinateur de son serveur. Les gens écrivent depuis leur téléphone comme d’habitude.

> **Pas essayé sur de vrais appareils.** LoRa a été essayé avec un programme qui imite l’appareil, et la radio bidirectionnelle entre deux serveurs sans aucun émetteur. Testez par vous-même avant de compter dessus.

Ce qu’il vous faut :

- **LoRa :** un appareil avec le micrologiciel Meshtastic. Choisissez-y votre région une fois avec l’application Meshtastic, sinon il n’émet pas.
- **Radio bidirectionnelle :** une radio avec un modem KISS, comme le programme gratuit Dire Wolf et un câble audio.

Étapes :

1. Ouvrez la ligne **LoRa** ou **Radio bidirectionnelle** et cliquez sur **Ajouter cette radio**.
2. Sous **Où est-elle branchée ?**, choisissez le port USB, ou **Sur le réseau, par son adresse**, puis saisissez l’adresse et le port de l’appareil.
3. Pour une radio bidirectionnelle, saisissez **Votre indicatif radio**. Il est envoyé avec chaque paquet.
4. Cliquez sur **Démarrer cette radio**. Rien n’est envoyé par radio avant cela. Son état apparaît sur la même ligne, avec un bouton **Supprimer**.

À quoi s’attendre :

- Un message privé part par radio quand la personne n’est connectée à aucun ordinateur relié. Si rien n’a jamais été entendu d’elle par radio, il attend d’abord 10 minutes.
- Les messages courts du salon public partent aussi, mais la plupart ne passent pas par la radio quand le salon est très actif.
- Le nom d’une personne éloignée n’apparaît dans la liste qu’après qu’on a entendu quelque chose d’elle. Commencez par un message court dans le salon public, de chaque côté.
- Les fichiers et le son restent sur le Wi-Fi et le câble. L’annonce d’un fichier dans une discussion privée peut arriver par radio avant que le fichier puisse être ouvert.
- Toute personne à portée peut lire et enregistrer les noms et les messages du salon public. Les messages privés restent chiffrés, mais d’autres peuvent voir qui écrit à qui.
- Sous Linux, votre utilisateur doit faire partie du groupe `dialout` pour utiliser un appareil USB. Certains systèmes l’appellent `uucp`.

### Voisins

<img src="images/fr/panel-neighbourhood.png" alt="La page Voisins avec ses options ouvertes et deux serveurs reliés" width="620">

Elle montre les serveurs reliés au vôtre, et combien d’ordinateurs du quartier fonctionnent en ce moment. Sous **Relier un ordinateur**, trois options s’ouvrent quand vous cliquez dessus :

| Option | Ce qu’elle fait |
|---|---|
| **Mon voisin veut me rejoindre** | Affiche la clé du quartier, 16 lettres et chiffres. Les ordinateurs qui ont la même clé forment un seul réseau |
| **Je veux rejoindre mon voisin** | Saisissez la clé de l’ordinateur du voisin et cliquez sur **Rejoindre le réseau**. Elle remplace votre propre clé |
| **Un ordinateur n’apparaît pas ?** | Saisissez l’adresse de l’autre ordinateur, comme `192.168.1.20`, et cliquez sur **Relier**. Votre propre adresse, à donner à un voisin, s’y trouve aussi |

Ne donnez la clé qu’aux propriétaires de serveurs. Une personne qui l’a ne peut pas lire les messages privés, mais elle peut inonder le réseau ou en faire disparaître des messages. Les étapes de liaison sont dans la section 9.

### Sécurité

<img src="images/fr/panel-security-on.png" alt="La page Sécurité avec le registre activé. Le verrouillage, en haut, est encore désactivé" width="620">

Cette page est nouvelle dans la version 0.7.0, et le verrouillage dans la 0.10.1. Ce qui s’y trouve reste sur cet ordinateur et n’est pas copié chez les voisins.

#### Verrouiller la page de gestion

Le verrouillage empêche les autres personnes qui utilisent cet ordinateur d’entrer dans la page de gestion. Il est désactivé tant que vous ne l’activez pas.

<img src="images/fr/panel-lock-form.png" alt="Activation du verrouillage" width="620">

1. Ouvrez **Sécurité** et, sous **Verrouiller la page de gestion**, activez **Code PIN ou mot de passe**.
2. Choisissez un **Code PIN** (au moins 6 chiffres) ou un **Mot de passe** (au moins 8 caractères), et saisissez-le deux fois.
3. Cliquez sur **Montrez-moi le code de récupération**, écrivez le code sur papier, gardez-le loin de l’ordinateur, et cochez la case. Le verrouillage ne peut pas être activé avant cela.
4. Cliquez sur **Activer le verrouillage**.
5. Si vous le souhaitez, activez aussi **Visage ou empreinte**. Ensuite, l’un ou l’autre ouvre la page.

<img src="images/fr/control-locked.png" alt="La page de gestion quand elle est verrouillée" width="440">

- **Pendant que la page est verrouillée, le serveur continue de fonctionner** et les messages arrivent.
- **Verrouiller maintenant** la verrouille aussitôt. Elle se verrouille aussi toute seule après 15 minutes sans utilisation. **Verrouiller après une inactivité de** change ce délai en 5 minutes ou une heure.
- **Si vous l’oubliez,** cliquez sur **Je l’ai oublié** dans la page verrouillée et saisissez le code de récupération. Cela ouvre la page, désactive le verrouillage, et efface le code PIN ou le mot de passe ainsi que l’empreinte. Vous pouvez ensuite en choisir un nouveau. Sans le code, il n’y a aucun autre moyen d’entrer.
- **Après 5 essais incorrects**, il faut attendre : 30 secondes d’abord, puis plus longtemps, jusqu’à 15 minutes. Un visage, une empreinte ou le code de récupération ouvrent quand même la page pendant ce temps. Le journal de sécurité note les essais incorrects.
- Changer le verrouillage, ou le désactiver, redemande le code PIN ou le mot de passe si vous l’avez saisi il y a plus de 5 minutes.
- **Visage ou empreinte** est vérifié par Windows ou macOS sur cet ordinateur, et le serveur ne les voit ni ne les enregistre jamais. Sous Windows, configurez d’abord Windows Hello. Sans caméra ou lecteur adapté, Windows demande son propre code PIN. Cela ne fonctionne pas sous Linux.
- **Ce que le verrouillage ne fait pas :** il n’arrête pas une personne qui utilise votre propre session sur cet ordinateur et modifie les fichiers du programme. Verrouillez donc aussi l’ordinateur.
- Si vous revenez à la version 0.8.0, la page s’ouvre sans verrouillage.

Nous avons essayé le verrouillage dans Chromium avec un lecteur d’empreintes simulé, et avec le programme Windows sous Wine, qui fait tourner des programmes Windows sous Linux. Les vrais Windows Hello, Touch ID et Safari n’ont pas été essayés.

#### Les journaux et le code de récupération

**Journal de sécurité.** Toujours actif. Il montre qui a rejoint, les blocages, les connexions refusées avec leur adresse IP, les règles changées, les ordinateurs reliés et les mises à jour. Chaque ligne est effacée après 30 jours. **Effacer le journal** efface tout immédiatement.

**Appels et appareils.** Désactivé tant que vous n’activez pas **Noter qui appelle qui, et depuis quel appareil**.

| Liste | Ce qu’elle montre |
|---|---|
| **Appels** | Qui a appelé qui, quand, combien de temps, et en audio ou en vidéo |
| **Appareils, pour les experts** | L’adresse IP et MAC, le modèle, le système et la version de l’application pour chaque connexion |

- Les membres sont prévenus avant de se connecter, et voient un signe permanent. Une personne qui n’est pas d’accord ne peut pas utiliser ce serveur.
- Ce que les gens disent et écrivent n’est jamais enregistré, et le serveur ne peut pas le lire.
- La liste n’est jamais complète. La page du navigateur et l’application Android depuis la version 0.4.0 demandent d’abord. Les applications plus anciennes, comme Android 0.3.0, se connectent sans être prévenues : rien n’est donc noté à leur sujet. Une personne d’un autre serveur apparaît comme « quelqu’un d’autre ».
- Une adresse MAC ou un modèle ne prouve pas de quel téléphone il s’agissait. La plupart des téléphones montrent à chaque réseau une adresse MAC inventée.

**Données conservées.** Tout ce que le serveur enregistre est chiffré sur le disque.

- **Sous Windows**, la clé est attachée à votre compte Windows. Cliquez sur **Afficher le code de récupération**, écrivez-le sur papier, et gardez-le loin de l’ordinateur. **Sans lui, les données sont perdues** si Windows est réinstallé ou si le disque passe dans un autre ordinateur.
- **Sur Mac et Linux**, la clé est un fichier du dossier de données. Activez le chiffrement de disque du système lui-même pour vous protéger contre le vol.

#### Déplacer le serveur vers un autre ordinateur

1. Sur l’ancien ordinateur Windows, ouvrez **Sécurité** et notez le code de récupération. Sur Mac ou Linux, sautez cette étape.
2. Cliquez sur **Arrêter le serveur**.
3. Copiez tout le dossier de données (son emplacement est dans la section 14) au même endroit sur le nouvel ordinateur.
4. S’il vient de Windows, créez un fichier texte nommé `recovery.txt` dans le dossier copié, et mettez-y le code.
5. Lancez le programme sur le nouvel ordinateur. Il supprime `recovery.txt` de lui-même une fois les données ouvertes.

Ne faites jamais tourner les deux exemplaires en même temps.

#### Le premier démarrage après la 0.6.0 ou une version antérieure

Les versions publiques passent directement de la 0.6.0 à la 0.13.0, puis à la 0.14.0, qui ajoute l’arabe et le français. Les versions entre la 0.6.0 et la 0.13.0 n’ont pas été publiées : ce que ce guide présente comme nouveau dans la 0.7.0, la 0.8.0, la 0.9.0 ou la 0.10.1 vous arrive donc aussi quand vous mettez à jour depuis la 0.6.0.

Le premier démarrage chiffre les anciennes données, et peut prendre un moment s’il y en a beaucoup. **Pendant 10 minutes**, vous pouvez encore revenir à la 0.6.0. Ensuite, le fichier non chiffré est effacé, et les versions antérieures ne démarrent plus avec ces données. Vérifiez donc peu après la mise à jour que vos membres et vos messages sont là.

- Si vous pensez vouloir revenir en arrière plus tard, arrêtez le serveur et copiez son dossier de données (section 14) avant la mise à jour. Cette copie n’est pas chiffrée : gardez-la en lieu sûr.
- Si vous revenez en arrière, les messages et les membres ajoutés pendant que la nouvelle version tournait ne sont plus là, et ils ne reviennent pas quand vous refaites la mise à jour.

### Réglages

<img src="images/fr/panel-settings.png" alt="La page Réglages" width="620">

| Option | Ce qu’elle fait |
|---|---|
| **Nom** | Ce que voient les voisins, comme « Maison du coin ». Cliquez sur **Enregistrer le nom** après l’avoir changé |
| **Laisser les téléphones proches trouver ce serveur tout seuls** | Activé au départ. Annonce le nom que vous avez donné au serveur, et son adresse, à tout le réseau, et par Bluetooth s’il est activé et si votre ordinateur en est capable. Si vous désactivez cette option, les téléphones rejoignent avec le code ou en saisissant l’adresse, et les serveurs reliés peuvent avoir besoin qu’on saisisse votre adresse |
| **Masquer le nom aux personnes qui n’ont pas rejoint** | Elles voient « Lockdown Chat » à la place. Cliquez sur **Enregistrer le nom** après avoir choisi |
| **Démarrer avec l’ordinateur et le garder éveillé** | Démarre le serveur quand quelqu’un ouvre une session, et retient la veille d’inactivité. Désactivé au départ |
| **Mises à jour** | L’état de votre version, l’ajout d’un fichier de mise à jour, et l’emplacement du fichier de l’application Android pour que les téléphones puissent la télécharger sans Internet (section 7). Expliqué plus bas |
| **Rapports de problèmes** | Les erreurs que les programmes ont notées, et si elles peuvent continuer vers lockdown.chat. Expliqué plus bas |
| **Numéro de contrôle** | Vingt chiffres qui identifient votre serveur. N’importe qui peut copier le nom de votre serveur, mais pas ce numéro. Une personne qui rejoint depuis l’application sans scanner le code le compare avec celui de son téléphone. L’application Android l’affiche depuis la version 0.3.0 |

Sous le numéro de contrôle se trouvent la version, la durée de conservation des messages et la taille des fichiers conservés.

N’utilisez ni votre nom de famille ni le numéro de votre maison comme nom du serveur si vous ne voulez pas que des personnes qui n’ont pas rejoint vous reconnaissent. Le nom est diffusé aux alentours.

### Mises à jour

<img src="images/fr/panel-updates.png" alt="La section des mises à jour après l’arrivée d’une version plus récente. Le numéro 0.6.1 est un exemple tiré d’un essai" width="420">

Une mise à jour voyage de serveur en serveur sans Internet : il suffit donc qu’une maison l’ajoute. Le programme ne cherche pas de mises à jour sur Internet.

1. Là où il y a Internet, téléchargez le fichier de mise à jour depuis la page Releases du projet. Son nom commence par `lockdown-update-`. Pour la version 0.14.0, c’est `lockdown-update-0.14.0.zip`.
2. Sur la page **Réglages**, cliquez sur **Ajouter un fichier de mise à jour** et choisissez le fichier tel quel, sans le décompresser.
3. Le fichier parvient de lui-même aux serveurs reliés, et chaque propriétaire voit un point à côté de **Réglages** dans le menu et, sur cette page, un bouton comme **Passer à la version 0.6.1**.
4. Chaque propriétaire clique sur le bouton de son propre ordinateur. Le serveur redémarre, et les téléphones se reconnectent seuls. Les messages restent enregistrés.

- Rien n’est installé tant que le propriétaire n’a pas cliqué sur le bouton, et un fichier sans la signature du projet est refusé.
- Si la nouvelle version ne démarre pas en 90 secondes, l’ancienne revient d’elle-même et un message vous le dit. Elle revient aussi si la nouvelle version s’arrête sans cesse avant d’avoir tourné dix minutes.
- Cela fonctionne à partir de la version 0.6.0, la première version publiée avec ce bouton. La mise à jour depuis la 0.6.0 avec le fichier de la 0.13.0 a été essayée sous Linux et sur un Windows simulé, pas sur un vrai PC Windows. Le premier démarrage après la 0.6.0 chiffre vos données conservées, et après 10 minutes vous ne pouvez plus revenir à la 0.6.0. Pour garder cette possibilité, arrêtez le serveur et copiez son dossier de données avant la mise à jour.
- Si vous avez une version antérieure à la 0.6.0, ou ne voulez pas utiliser le fichier, téléchargez vous-même la dernière version, arrêtez le serveur, mettez le nouveau programme à la place de l’ancien, et lancez-le. Vos messages restent, car les deux utilisent le même dossier de données. Gardez le même dossier et le même nom de fichier. Si vous mettez le nouveau programme dans un autre dossier et que **Démarrer avec l’ordinateur et le garder éveillé** est activé, désactivez puis réactivez cette option. Sinon, l’ancien programme démarre à l’ouverture de session suivante, il ne peut pas ouvrir les données chiffrées, et le serveur reste éteint.
- Un fichier de mise à jour peut aussi contenir l’application Android, que les gens téléchargent ensuite depuis la page du serveur. Si vous y mettez vous-même un fichier `app.apk`, les gens reçoivent le vôtre, sauf si la mise à jour apporte une version plus récente de l’application. Le serveur transmet de la même façon les mises à jour de Lockdown Chat pour Windows. Les personnes qui ont l’application Android 0.3.0 ou plus récente reçoivent la mise à jour dans l’application (section 7). Avec la 0.2.0 ou une version antérieure, installez le nouveau fichier par-dessus à la main.

### Rapports de problèmes

Quand quelque chose se passe mal, Lockdown Server, Lockdown Chat pour Windows et l’application Android depuis la 0.9.0 notent l’erreur sur l’appareil. Un rapport à son sujet aide à trouver la panne. Il va au propriétaire du serveur, et de là au projet seulement si le propriétaire l’autorise.

<img src="images/fr/panel-reports.png" alt="Les rapports de problèmes sur la page Réglages. Les deux rapports sont des exemples tirés d’un essai sous Linux" width="620">

| Un rapport contient | Il ne contient pas |
|---|---|
| Le type d’erreur, un code, et l’endroit du programme où elle s’est produite | Les messages, ni les noms des personnes, des serveurs, des réseaux et des fichiers |
| La version du programme, le système, et la marque et le modèle de l’appareil | Les clés, les codes d’accès, les adresses réseau ni votre lieu |
| Le jour, et une note si vous en écrivez une | La personne qui l’a envoyé, ni l’heure |

- **Un rapport n’arrive au serveur** qu’après que la personne l’a vu en entier et a choisi **Envoyer**, sauf si elle a choisi l’envoi automatique. La section 6 montre comment faire sur un ordinateur Windows, et la section 7 dans l’application Android.
- **Lire un rapport :** ouvrez sa ligne et cliquez sur **Afficher**. La liste ne dit pas qui l’a envoyé. Dans un petit foyer, le modèle du téléphone ou de l’ordinateur peut quand même le révéler, et la note aussi.
- **Un rapport sur le serveur lui-même :** cliquez sur **Signaler un problème**, écrivez ce qui s’est passé, et cliquez sur **Enregistrer le rapport**. Si le serveur s’est arrêté à cause d’une erreur, une ligne en haut de la page le propose au démarrage suivant.
- **Erreurs de ce serveur :** choisissez **Me demander**, **Envoyer automatiquement** (un par jour au maximum) ou **Ne pas envoyer**.
- La page de discussion dans le navigateur d’un téléphone n’envoie aucun rapport. Les applications Android antérieures à la 0.9.0 et les applications iPhone antérieures à la 0.5.0 n’en envoient pas non plus.

**Envoyer les rapports à lockdown.chat quand il y a Internet** est désactivé tant que vous ne l’activez pas.

- C’est le seul cas où le serveur contacte Internet de lui-même. Sans Internet, les rapports attendent.
- Votre fournisseur d’accès peut alors voir que votre maison contacte lockdown.chat. Le site, et Cloudflare qui le porte, voient votre adresse Internet, et Cloudflare pourrait lire les rapports.
- Seuls les rapports dont l’expéditeur a laissé **Peut aussi aller au site du projet** activé sont transmis, 20 par jour au maximum. Seul l’auteur du projet les lit là-bas.

Les rapports restent sur le serveur jusqu’à 90 jours, 500 au maximum. **Supprimer tous les rapports** les retire de votre serveur, mais pas ceux qui sont déjà arrivés au site. Pour en faire supprimer un là-bas, écrivez à contactme@lockdown.chat en donnant son numéro, le `id` du rapport.

### Avertissements en haut de la page

| Avertissement | Que faire |
|---|---|
| L’adresse de cet ordinateur a changé | Le mieux : redonnez à l’ordinateur son ancienne adresse en la réservant dans le routeur (section 10), et les comptes des personnes qui utilisent le navigateur reviennent. Sinon, réimprimez l’affiche. Seules les personnes qui ont gardé leur texte de compte récupèrent leur compte (section 6) |
| Certains téléphones indiquent une date plus avancée | Vérifiez la date de cet ordinateur. Si elle est fausse, réglez-la |
| Ce serveur s’est arrêté par erreur et a été relancé | Il fonctionne de nouveau, et vous n’avez rien à faire. **Voir le rapport** montre ce qui a été noté, et **Pas maintenant** masque la ligne |
| Un autre ordinateur fonctionne avec une copie des données de ce serveur | Arrêtez le programme sur cet autre ordinateur, supprimez son dossier de données, puis relancez-le. Les deux ne peuvent pas se relier, et des messages peuvent se perdre |

## 5. Quelle technologie utiliser

Prenez le Wi-Fi comme base, le câble partout où vous le pouvez, et le Bluetooth pour les personnes proches mais hors du réseau.

| Technologie | Utile pour | Transporte aujourd’hui | Comment l’activer |
|---|---|---|---|
| Le Wi-Fi du routeur | La maison et ses environs | Messages, fichiers et appels | Mettez l’ordinateur et les téléphones sur le même réseau |
| Câble réseau | De l’ordinateur au routeur ou au répéteur | Messages, fichiers et appels | Branchez-le. Aucun réglage |
| Diffusion depuis l’ordinateur | Les urgences sans routeur | Messages, fichiers et appels | **Connexions**, puis **Wi-Fi diffusé par l’ordinateur** |
| Bluetooth sur l’ordinateur | Les téléphones proches qui ont l’application | Messages. Ni fichiers ni appels | L’interrupteur **Bluetooth** sous **Connexions** dans la page de gestion |
| LoRa ou radio bidirectionnelle sur l’ordinateur | Deux maisons éloignées que le Wi-Fi ne peut pas relier | Messages courts seulement, lentement | **Connexions**, puis **LoRa** ou **Radio bidirectionnelle**, avec un appareil de chaque côté |
| Bluetooth entre téléphones | L’application sans aucun serveur | Textes et extraits vocaux. Ni fichiers ni appels | Fonctionne dans l’application |
| Relais | Faire passer un message par des téléphones en chemin | Messages | Activé d’origine dans l’application |

L’application Android ajoute des moyens qui fonctionnent sans ordinateur. Tous sont désactivés tant que vous ne les activez pas, sauf le premier sur une nouvelle installation. La section 7 les explique :

| Moyen | Utile pour | Transporte | Demande |
|---|---|---|---|
| Wi-Fi sans ordinateur | Les personnes sur le même routeur | Textes, extraits vocaux, appels, photos et fichiers | Un routeur en marche |
| Point d’accès depuis votre téléphone | Un groupe proche sans routeur | Textes, extraits vocaux, appels, photos et fichiers | De scanner un code à l’écran |
| Wi-Fi Direct | Deux téléphones Android proches l’un de l’autre | Textes, extraits vocaux, appels, photos et fichiers | Android 10 ou plus récent |
| Wi-Fi Aware | Deux téléphones proches l’un de l’autre | Textes, extraits vocaux, appels, photos et fichiers | Android 10 ou plus récent, et deux téléphones compatibles |
| Bluetooth classique | Deux téléphones Android proches l’un de l’autre | Textes et extraits vocaux | Une association déjà faite, ou de choisir le téléphone dans une liste |
| Bluetooth longue portée | Deux téléphones plus éloignés | Textes et extraits vocaux | Android 10 ou plus récent, et deux téléphones compatibles |
| Mise en contact de deux téléphones (NFC) | Un échange rapide face à face | Textes et extraits vocaux | Le NFC dans les deux téléphones |
| Messages transportés à la main | Un lieu qu’aucun réseau n’atteint | Fichier : textes et extraits vocaux. Codes : quelques messages pour une personne | Une clé USB ou une carte mémoire, ou un appareil photo |
| Par le son | Deux téléphones dans une même pièce | Texte seulement | Un haut-parleur et un micro |
| LoRa | De plus longues distances que le Wi-Fi | Texte seulement, lentement | Un appareil Meshtastic de chaque côté |
| Talkies-walkies | Les personnes qui ont une radio analogique | Texte seulement, lentement | Un câble audio ou un modem |

Le logiciel n’utilise ni l’UWB, ni les SMS, ni les satellites. Les SMS ont été écartés exprès : l’autorisation qu’ils demandent pousse la protection de Google à bloquer l’installation de l’application hors de la boutique, [dans les pays où cette protection est active](https://developers.google.com/android/play-protect/warning-dev-guidance).

## 6. Discuter depuis le navigateur d’un téléphone (iPhone et Android)

Il n’y a rien à installer. C’est aujourd’hui le moyen le plus simple pour un iPhone. Une première application iPhone est décrite à la fin de la section 7.

### Rejoindre

<img src="images/fr/phone-join.png" alt="L’écran pour rejoindre" width="260"> <img src="images/fr/phone-list.png" alt="La liste des discussions" width="260">

1. Connectez-vous au Wi-Fi du serveur. Si le téléphone dit que le réseau n’a pas d’Internet, choisissez d’y rester.
2. Scannez le code avec l’appareil photo, ou saisissez l’adresse dans le navigateur.
3. Saisissez **Votre nom**. Aucun numéro de téléphone ni e-mail n’est demandé.
4. Saisissez le **Code d’accès** si la page le demande, puis touchez **Rejoindre**.
5. Après la première fois, la page vous demande d’enregistrer votre texte de compte. Touchez **L’enregistrer** et copiez le texte en lieu sûr. C’est lui qui vous rendra votre compte si l’adresse de la page change.

### Trois règles qui protègent votre compte dans le navigateur

Votre compte et vos messages sont enregistrés dans le navigateur lui-même, pas sur le serveur. Donc :

- **Utilisez toujours la même adresse.** Une autre adresse, comme le serveur d’un voisin, vous donne un nouveau compte sans vos anciens messages. Pour y rester la même personne, déplacez votre compte comme expliqué plus bas.
- **N’utilisez pas la navigation privée, et n’effacez pas les données du site.** L’une ou l’autre fait perdre le compte et ses messages.
- **Sur un iPhone, ouvrez la page tous les quelques jours.** Safari supprime [les données d’un site après sept jours d’utilisation du navigateur sans interaction avec ce site](https://webkit.org/?p=10218). Nous ne l’avons pas testé sur un vrai iPhone.

### Déplacer votre compte vers une autre adresse

Vous en avez besoin si vous passez au serveur d’un voisin, ou si l’adresse de l’ordinateur change. Copiez le texte avant le changement, car l’ancienne page ne s’ouvre plus après.

<img src="images/fr/phone-move.png" alt="Le premier écran avec la case pour un compte venant d’une autre page" width="260">

1. Sur l’ancienne page, ouvrez **Déplacer mon compte** sous la liste des personnes, puis touchez **Afficher le texte** et copiez-le.
2. Sur le premier écran de la nouvelle page, ouvrez **J’ai déjà un compte sur une autre page**.
3. Collez le texte et touchez **Utiliser ce compte**.

Les gens voient la même personne, avec le même numéro de sécurité. Les anciens messages restent sur l’ancienne page et ne sont pas déplacés. N’utilisez le compte que sur une page à la fois.

Si l’adresse a changé et que vous n’aviez pas enregistré le texte, demandez au propriétaire du serveur de redonner à l’ordinateur son ancienne adresse dans le routeur. Votre page et votre compte s’ouvrent alors comme avant.

> **Ce texte est un secret.** Toute personne qui l’a peut lire vos nouveaux messages et écrire à votre place. Ne l’envoyez à personne.

### Discuter

<img src="images/fr/phone-chat.png" alt="Une discussion privée avec un fichier" width="260"> <img src="images/fr/phone-room.png" alt="Le salon public" width="260">

- **Salon public :** tout le quartier peut le lire. Il n’est pas privé. Utilisez-le pour les annonces, par exemple où trouver de l’eau et des médicaments.
- **Discussion privée :** touchez le nom d’une personne. Les messages sont chiffrés entre vous deux. Un point vert signifie qu’elle est connectée quelque part dans le quartier en ce moment.
- **Si elle n’est pas connectée**, écrivez comme d’habitude. Le message attend sur le serveur pendant sept jours.
- **Fichier :** envoie une image ou un fichier de 25 Mo au maximum. La personne qui le reçoit touche **Ouvrir**, puis **Enregistrer**. Le son et la vidéo se lisent dans la discussion si le navigateur prend en charge leur format. Si la connexion se coupe pendant l’envoi, la page réessaie et reprend là où elle s’était arrêtée, tant qu’elle reste ouverte.
- **Ce qu’une image dit de vous :** depuis le serveur 0.10.1, la page retire le lieu, l’heure et l’appareil d’une image avant de l’envoyer. Si elle ne le peut pas, et pour les vidéos que le navigateur reconnaît, elle vous demande d’abord. Les fichiers GIF et tous les autres fichiers sont envoyés tels quels, avec tout ce qu’ils contiennent. Les images envoyées depuis la page avec des versions antérieures contiennent encore ces détails.
- **Message vocal :** si vous en recevez un, touchez **Écouter le message vocal**. Le nombre à côté est sa durée. Un iPhone a besoin d’iOS 18.4 ou plus récent, et un Mac de macOS 15.4 ou plus récent, [selon les notes d’Apple](https://developer.apple.com/documentation/safari-release-notes/safari-18_4-release-notes). Nous ne l’avons pas essayé sur des appareils Apple.
- **Wi-Fi :** ce bouton n’apparaît que dans les discussions privées. Il envoie à cette personne le nom et le mot de passe d’un réseau. Remplissez-les et touchez **Partager**. Personne d’autre ne peut les lire, mais la personne peut les transmettre, et le seul moyen de les reprendre est de changer le mot de passe dans votre routeur. Les personnes qui utilisent l’application Android 0.2.0 les voient aussi.

| Affiché sous votre message | Signification |
|---|---|
| En attente du serveur | Il n’a pas quitté votre téléphone. Il part quand la connexion revient et que la page est ouverte |
| Conservé sur le serveur | Il est arrivé au serveur. La personne ne l’a pas reçu, ou n’a pas encore accepté votre demande |
| Reçu | Il est arrivé sur son appareil. Cela ne veut pas dire qu’elle l’a lu |
| Non envoyé | Il a été refusé. La raison est en bas de la discussion |

Les messages du salon public n’affichent jamais « Reçu ».

### Demandes d’aide et de secours

> **Une demande n’atteint ni une ambulance, ni les pompiers, ni aucune autorité.** Si vous pouvez les appeler, appelez d’abord. Elle n’atteint que vos voisins sur ce réseau, et personne ne peut promettre que quelqu’un viendra.

C’est une nouveauté de la version 0.8.0. **Demandes d’aide** est la première ligne de la liste des personnes.

<img src="images/fr/help-pick.png" alt="Les types de demande" width="230"> <img src="images/fr/help-form.png" alt="Rédaction d’une demande de secours" width="230"> <img src="images/fr/help-mine.png" alt="La demande après sa publication" width="230">

**Pour demander de l’aide :**

1. Ouvrez **Demandes d’aide** et touchez **Demander de l’aide**.
2. Choisissez le type : **Secours**, **Médical**, **Eau**, **Nourriture**, **Aide** ou **Général**.
3. Dites ce qui s’est passé, où, et combien de personnes sont concernées. Tout cela est facultatif, mais sans lieu, personne ne sait où aller.
4. Touchez **Publier maintenant**. Si vous êtes hors ligne, la page garde la demande et l’envoie quand la connexion revient, tant que la page est ouverte.

**Tout le réseau peut lire la demande, le lieu et votre nom, et elle ne peut pas être reprise.** Elle n’a besoin de l’accord de personne et passe avant les messages ordinaires. Gardez les détails privés sur la santé pour une discussion privée.

« Copiée sur 3 ordinateurs du quartier » compte ce serveur et les serveurs reliés directement à lui qui ont la version 0.8.0 ou plus récente. Cela ne dit pas que quelqu’un a lu la demande.

<img src="images/fr/help-alarm.png" alt="L’alerte sur le téléphone d’un voisin" width="230"> <img src="images/fr/help-offer.png" alt="Proposer son aide" width="230"> <img src="images/fr/help-offers.png" alt="La proposition, telle que la voit la personne qui a demandé" width="230">

**Pour aider quelqu’un :** ouvrez la demande, touchez **Je peux aider**, choisissez quand vous pouvez être là, et touchez **Envoyer**. Seule la personne qui a demandé voit votre proposition. Vous pouvez ensuite vous écrire tous les deux en privé. Si vous ne vous connaissiez pas, elle ne peut vous écrire que jusqu’à la fin de la demande ou jusqu’à ce que vous touchiez **Je ne peux plus aider**, sauf si vous lui avez écrit vous-même.

**Quand une proposition arrive :** touchez **Quelqu’un arrive**. Le quartier voit alors « Quelqu’un a dit qu’il arrive », et d’autres peuvent encore proposer leur aide. Si la personne ne vient pas, touchez **Personne n’est venu**. Quand c’est fini, touchez **Terminer la demande**. Votre page et celles des autres effacent alors le lieu et les détails.

<img src="images/fr/help-list.png" alt="La liste, la plus urgente en premier" width="230"> <img src="images/fr/help-sounds.png" alt="Choix des demandes qui font un son" width="230">

| Type | Combien de temps elle compte comme actuelle | Son au départ |
|---|---|---|
| Secours, Médical | 24 heures. Ensuite, elle passe dans **Sans nouvelles** et y reste quelques jours | Activé |
| Eau, Nourriture, Aide | 48 heures | Désactivé |
| Général | 72 heures | Désactivé |

- Avant la fin du délai, votre page demande si vous en avez encore besoin. Répondez **Oui, j’en ai encore besoin** pour la renouveler.
- **Sons d’alerte**, en bas de la liste, règle le son de chaque type. Vous pouvez rendre un type silencieux, mais ses demandes vous parviennent toujours.
- **La page ne peut sonner que tant qu’elle est ouverte et que l’écran est allumé.** Touchez la page une fois après l’avoir ouverte, car les navigateurs bloquent le son avant un premier toucher.
- **Masquer cette demande pour moi** retire une demande de votre liste seulement.
- Si vous avez bloqué quelqu’un, ses demandes de secours et médicales apparaissent quand même, sans son, et les détails s’ouvrent quand vous touchez.
- Le mode caché prend fin quand vous publiez une demande, car une demande montre votre nom. Vous pouvez proposer votre aide en restant caché.
- Vous pouvez avoir 3 demandes ouvertes. Une quatrième remplace la plus ancienne, mais jamais une demande de secours ou médicale par une demande moins urgente.
- L’application Android a ces demandes dans un onglet à part depuis la version 0.5.0 (section 7). Les versions antérieures les affichent comme des messages ordinaires dans le salon public.

### Vérifier qui est une personne

<img src="images/fr/phone-verify.png" alt="Le numéro de sécurité après avoir touché Vérifier" width="260">

N’importe qui peut saisir n’importe quel nom. Pour être sûr, touchez **Vérifier** sur les deux appareils quand vous êtes ensemble, et comparez les numéros de sécurité. S’ils sont identiques, vous écrivez à la bonne personne.

### Demandes de message : quand une nouvelle personne vous écrit

<img src="images/fr/phone-request.png" alt="Une demande et ses trois boutons" width="260"> <img src="images/fr/phone-reach.png" alt="Qui peut me joindre" width="260">

Le premier message d’une personne à qui vous n’avez jamais écrit n’ouvre pas de discussion. Il attend sous **Demandes de message** dans la liste des personnes, avec le nom de la personne et un code court à côté. Les fichiers, les images, les messages vocaux et les mots de passe Wi-Fi n’y sont pas ouverts. Vous voyez seulement leur type.

| Bouton | Ce qui se passe |
|---|---|
| **Accepter** | La discussion s’ouvre, et la personne voit maintenant « Reçu » |
| **Refuser** | La demande est supprimée, ainsi que ce que cette personne vous enverra plus tard en privé |
| **Bloquer** | La même chose, et vous ne voyez plus ce qu’elle écrit dans le salon public |

Personne n’apprend ce que vous avez choisi. L’expéditeur continue seulement de voir « Conservé sur le serveur ». Écrire à une personne l’accepte aussi. Une demande est supprimée après 30 jours.

Ouvrez **Qui peut me joindre** sous la liste des personnes pour choisir :

| Option | Ce qu’elle fait |
|---|---|
| **Les nouvelles personnes après mon accord** | Le réglage d’origine. Elles arrivent sous forme de demandes |
| **Tout le monde** | Les nouvelles personnes peuvent vous écrire directement |
| **Personne de nouveau** | Les messages des nouvelles personnes sont écartés, et vous ne voyez aucune demande |
| **Mode caché** | Les autres ne vous trouvent pas dans la liste des membres, et vous paraissez absent à ceux qui vous connaissent. Les personnes à qui vous écrivez voient votre nom. Vous ne pouvez pas écrire dans le salon public tant que vous êtes caché |
| **Refusé et bloqué** | Toutes les personnes que vous avez refusées ou bloquées, avec **Annuler** à côté de chacune |

Le mode caché vous cache aux autres membres, **pas au propriétaire du serveur**. Le propriétaire vous voit toujours dans la liste des membres et dans le registre, et les serveurs voient à qui vous écrivez.

Le bouton **Bloquer** en haut d’une discussion bloque cette personne sur votre appareil. Ce n’est pas la même chose qu’un blocage par le propriétaire d’un serveur, qui ferme ce serveur à une personne.

Avant la version 0.8.0, cette ligne s’appelait **Demandes**. L’application Android a aussi les demandes de message et le mode caché (section 7). L’application iPhone aussi.

### Si le serveur garde un registre des appels

<img src="images/fr/phone-record.png" alt="La question avant la connexion" width="260"> <img src="images/fr/phone-recording.png" alt="Le signe permanent" width="260">

Le propriétaire d’un serveur peut activer un registre des appels et des appareils (section 4). La page vous dit alors ce qui est noté et pendant combien de temps, avant que vous vous connectiez. **J’accepte, continuer** vous connecte. **Quitter** ne le fait pas, et vous ne pouvez pas utiliser ce serveur. Tant que vous êtes connecté, le signe **Ce serveur note les appels** reste en haut. Touchez-le pour relire le texte.

Ce que vous dites et écrivez n’est jamais enregistré, et le serveur ne peut pas le lire.

### Limites de la page du navigateur

- Aucune notification. Ouvrez la page pour voir ce qui est nouveau. Seules les demandes d’aide sonnent, et seulement quand la page est ouverte.
- Ni appels ni enregistrement du son, car les navigateurs bloquent le micro sur une page sans certificat reconnu. Pas de Bluetooth. Les appels et l’enregistrement sont dans l’application Android.
- La page arrive au téléphone par une connexion non chiffrée à l’intérieur du réseau. Une personne qui contrôle le réseau pourrait la modifier, puis prendre vos clés, lire vos messages privés et écrire à votre place. **N’utilisez cette page que sur un réseau de confiance.**
- Le navigateur attache votre compte à l’adresse de l’ordinateur, comme 192.168.1.10. Si un autre ordinateur a la même adresse, même sur un autre réseau, il pourrait lire ce que le navigateur a enregistré pour cette adresse.
- La page garde les 1500 derniers messages.

### Messages depuis un ordinateur : Lockdown Chat pour Windows

Publié pour la première fois avec la version 0.13.0. Lockdown Chat est un programme à part pour écrire aux gens depuis un ordinateur, avec un grand écran et un clavier. Il a son propre compte et n’a pas besoin d’un serveur sur cet ordinateur. Il n’existe que pour Windows à ce jour. Sur Mac ou Linux, ouvrez la page de discussion dans le navigateur, comme sur un téléphone.

> Essayé sous Linux dans Chromium, entre des ordinateurs simulés : rejoindre, une demande de message, des réponses, une image, une demande d’aide, le verrouillage, des appels avec son et vidéo, des messages vocaux, la liaison d’appareils et un rapport de problème. Le micro et la caméra étaient imités. Le programme Windows a été essayé sous Wine. Le propriétaire du projet a essayé la 0.12.0 sur ses propres appareils et la 0.13.0 sur un vrai PC Windows, et indique que les deux fonctionnent. Ce retour est général : il ne confirme pas chaque fonction. La version 0.13.0 ajoute les rapports de problèmes. Il n’y a aucun résultat distinct pour les appels avec un vrai téléphone, Firefox, le vrai Bluetooth ou une vraie recherche Wi-Fi. Une partie peut ne pas fonctionner sur votre ordinateur.

**L’installer**

1. Téléchargez `lockdown-chat-windows.zip` depuis la page Releases, ou `lockdown-chat-windows-arm.zip` pour Windows sur ARM. Comparez sa somme de contrôle avec `SHA256SUMS.txt`.
2. Faites un clic droit sur le fichier, choisissez **Extraire tout**, et placez le dossier à un endroit où il restera.
3. Ouvrez `lockdown-chat-windows.exe`. Si SmartScreen apparaît, choisissez **Informations complémentaires**, puis **Exécuter quand même**. Si le pare-feu demande, autorisez-le sur les réseaux **privés**.
4. Votre navigateur ouvre la page. Elle ne s’ouvre que sur cet ordinateur. Le programme place un raccourci dans le menu Démarrer et un autre sur le bureau.

**Créer votre compte**

<img src="images/fr/pc-account.png" alt="La première page" width="620">

1. Choisissez **Non, je suis nouveau** et saisissez votre nom.
2. Sous **Serveurs proches**, cliquez sur **Rejoindre le réseau**. Comparez le numéro avec le numéro de contrôle de la page **Réglages** du serveur, et cliquez sur **Les numéros sont identiques, rejoindre**. Si votre serveur n’apparaît pas, cliquez sur **Saisir l’adresse d’un serveur**.
3. Cliquez sur **Afficher le code**, écrivez le code de récupération sur papier, et gardez-le loin de l’ordinateur. **Sans lui, votre compte est perdu avec l’ordinateur.**

<img src="images/fr/pc-radar.png" alt="Le radar sur un ordinateur" width="620">

| Page | À quoi elle sert |
|---|---|
| **Radar** | Les serveurs, les personnes qui utilisent l’application, les réseaux Wi-Fi et les appareils Bluetooth proches de vous. Plus c’est près du centre, plus le signal est fort. La position n’indique pas la direction |
| **Discussions** | Le salon public, les discussions privées et les demandes de message |
| **Demandes d’aide** | Demander de l’aide et en proposer, comme décrit plus haut. **Sons d’alerte** est en bas |
| **Moyens de connexion** | Un interrupteur pour chaque moyen, les serveurs que vous avez rejoints, et un réseau Wi-Fi diffusé par cet ordinateur quand il n’y a pas de routeur |
| **Mon compte** | Votre nom, vos appareils, le code de récupération, le verrouillage, le mode caché, qui peut vous écrire, et la fermeture du programme |

<img src="images/fr/pc-chat.png" alt="Une discussion sur un ordinateur" width="620">

- **Envoyer :** appuyez sur Entrée pour envoyer, et sur Maj avec Entrée pour aller à la ligne. Le trombone envoie un fichier de 25 Mo au maximum, ou faites glisser le fichier dans la discussion. Les fichiers demandent un serveur.
- **Images :** les images JPEG, PNG et WebP sont envoyées sans le lieu, l’heure ni l’appareil. Pour les autres images et pour les vidéos, le programme vous prévient d’abord que le fichier part tel quel.
- **Sans serveur**, vous joignez directement les personnes du même réseau, avec des messages et des messages vocaux, et les téléphones proches par Bluetooth. Les appels et les fichiers demandent un serveur.
- **Les messages arrivent quand le navigateur est fermé**, tant que le programme tourne. Sous Windows, il démarre avec l’ordinateur dès que vous avez créé un compte. Désactivez cela avec **Démarrer avec Windows** sous **Mon compte**.
- **Les alertes ne sonnent que tant que la page est ouverte**, même en arrière-plan. Autorisez les notifications du navigateur quand la page le propose.
- **Arrêter la connexion**, en bas du menu, arrête tout envoi et toute réception. Ce que vous écrivez attend.
- **Pour le fermer complètement,** utilisez **Fermer le programme** sous **Mon compte**. Fermer l’onglet ne suffit pas.

<img src="images/fr/pc-ways.png" alt="Les moyens de connexion sur un ordinateur" width="620">

**Messages vocaux.** Cliquez sur le micro à côté du champ de message, parlez, et cliquez sur **Envoyer**. Un message dure 30 secondes au maximum. **Annuler** le jette. Le navigateur demande une fois l’accès au micro.

**Appels.** Dans une discussion privée, cliquez sur **Appeler** ou **Appel vidéo**.

<img src="images/fr/pc-call-in.png" alt="Un appel vidéo arrive" width="620">

- L’autre personne répond avec **Répondre**, qui n’envoie que le son, ou **Avec la caméra**.
- Quand la connexion faiblit, l’image s’arrête d’abord, puis le son. Vous pouvez vous écrire tout le temps, et ce qui s’est arrêté revient de lui-même.
- Un appel demande un serveur auquel vous êtes tous les deux connectés, et un navigateur capable d’encoder lui-même le son et l’image, comme Chrome ou Edge. Si le vôtre ne le peut pas, la page le dit.
- Si un appel arrive quand aucune page n’est ouverte, le programme en ouvre une. Il doit être en marche. Si la page est verrouillée, déverrouillez-la pour répondre.
- Vous ne pouvez pas appeler une personne qui utilise la page dans le navigateur d’un téléphone. Les appels entre ce programme et un vrai téléphone n’ont encore aucun résultat distinct.

**Sur le même ordinateur que le serveur.** Lockdown Server et Lockdown Chat tournent côte à côte. Vous pouvez fermer ou supprimer l’un sans l’autre. L’ordinateur a un seul Bluetooth et un seul point d’accès, et ils appartiennent au serveur tant qu’il tourne. Il transmet vos messages. Quand le serveur est fermé, Lockdown Chat les utilise lui-même.

**Mises à jour.** Lockdown Chat reçoit une nouvelle version du serveur auquel il est connecté, et ne l’installe qu’avec votre accord. Vous pouvez aussi le fermer avec **Fermer le programme** et mettre le nouveau fichier à la place de l’ancien. Votre compte et vos messages restent. Une mise à jour de ce programme par un serveur n’a encore aucun résultat distinct.

**Un compte sur plusieurs ordinateurs.** Vous pouvez relier jusqu’à quatre autres ordinateurs à un compte. Les nouveaux messages arrivent sur tous, et ce que vous écrivez sur n’importe lequel part en votre nom. Un téléphone peut en faire partie, avec l’application Android 0.8.0 ou plus récente ou l’application iPhone 0.4.6 ou plus récente (section 7). Le serveur doit avoir la version 0.11.0 ou plus récente.

1. Connectez les deux ordinateurs au même serveur. Sur le nouveau, choisissez **Oui, sur un autre appareil** au premier démarrage, et rejoignez le serveur quand le programme le demande.
2. Sur le nouvel ordinateur, cliquez sur **Afficher un code ici**. Un code de 8 lettres et chiffres apparaît.
3. Sur votre premier ordinateur, ouvrez **Mon compte**, cliquez sur **Relier un appareil**, puis sur **Saisir le code de l’autre appareil**, et saisissez le code.
4. Chaque ordinateur affiche six chiffres. Saisissez les chiffres de chacun sur l’autre quand il le demande. Cela prouve que personne ne s’est glissé entre les deux.
5. Sur le nouvel ordinateur, cliquez sur **Oui, relier**.

<img src="images/fr/pc-link-digits.png" alt="Le premier ordinateur demande les chiffres du nouveau" width="620">

> Un appareil relié lit vos messages et écrit en votre nom. Ne saisissez les chiffres que si le nouvel ordinateur est à vous et devant vous.

<img src="images/fr/pc-user-account.png" alt="Mon compte avec un ordinateur relié" width="620">

- **Le premier ordinateur est l’appareil principal.** Lui seul peut relier et retirer des appareils, et seul son code de récupération rend le compte. Si vous perdez à la fois l’appareil principal et ce code, le compte ne peut pas être récupéré.
- **Les anciens messages** ne viennent pas d’eux-mêmes. Sur l’appareil principal, cliquez sur **Envoyer les anciens messages** à côté du nouvel ordinateur, et choisissez **Les 30 derniers jours** ou **Tout**. Les fichiers ne viennent que si le serveur les a encore.
- **Si un ordinateur est perdu,** cliquez sur **Supprimer** à côté de lui sur l’appareil principal. Rien de nouveau ne lui parvient. S’il est connecté à ce moment-là, ses messages sont effacés. Sinon, ce qu’il contient y reste.
- Quand un appareil est ajouté, un avis apparaît sur vos appareils. Si ce n’était pas vous, retirez-le.
- Les serveurs et les personnes à qui vous écrivez peuvent voir combien d’appareils a votre compte.

**Réunir deux comptes.** Si vous avez créé un compte sur chacun de deux ordinateurs, vous pouvez n’en faire qu’un.

1. Connectez les deux au même serveur, désactivez le mode caché sur les deux, et retirez d’abord les appareils reliés s’il y en a.
2. Sur les deux, ouvrez **Mon compte** et cliquez sur **Réunir deux comptes**. Sur le compte que vous voulez garder, choisissez **Ce compte reste**, et sur l’autre **L’autre compte reste**. Gardez celui que le plus de gens connaissent.
3. Continuez avec le code et les chiffres, comme pour relier, et confirmez avec **Oui, les réunir**.

<img src="images/fr/pc-merge.png" alt="Quel compte reste" width="620">

- La réunion prend effet après au moins trois jours pendant lesquels le serveur tourne. D’ici là, les deux comptes fonctionnent comme avant, et chaque ordinateur peut l’arrêter avec **Arrêter**.
- **Après cela, c’est irréversible.** Les gens voient alors une seule personne et une seule conversation. Les personnes que vous avez bloquées dans un compte sont bloquées dans les deux.
- Les serveurs et les personnes qui connaissent les deux comptes apprennent aussitôt qu’ils appartiennent à la même personne. Arrêter la réunion n’y change rien.

**Le verrouillage.** Il est désactivé au départ. Activez **Verrouillage de ce programme** sous **Mon compte** et choisissez un code PIN ou un mot de passe, puis ajoutez votre visage ou votre empreinte si vous le souhaitez. Il est distinct du verrouillage de la page de gestion. Les messages arrivent toujours pendant qu’il est verrouillé. Si vous l’oubliez, le code de récupération de votre compte l’ouvre.

**La page ne s’ouvre que depuis le programme.** Si vous copiez son adresse dans un autre navigateur, elle ne s’ouvre pas. Double-cliquez de nouveau sur le programme à la place.

**Rapports de problèmes.** Si quelque chose se passe mal, vous pouvez le signaler au propriétaire de votre serveur. Sous **Mon compte**, cliquez sur **Signaler un problème**.

<img src="images/fr/pc-report.png" alt="Un rapport avant son envoi. Il vient d’un essai sous Linux" width="340">

1. Écrivez ce qui s’est passé, si vous le souhaitez. N’écrivez ni noms ni adresses.
2. Lisez ce qui sera envoyé. Tout est affiché, et il n’y a ni messages, ni noms, ni clés, ni adresses, ni lieu.
3. Désactivez **Peut aussi aller au site du projet** si seul le propriétaire de votre serveur doit le recevoir.
4. Cliquez sur **Envoyer**. La page nomme le serveur qui reçoit le rapport, et il ne va à aucun autre.

- **Me demander** est le choix de départ. Après un plantage, une ligne propose le rapport une fois, et rien ne part sans vous. **Envoyer automatiquement** en envoie un par jour au maximum, sans note, et seulement au serveur auquel vous êtes connecté quand vous faites ce choix. **Ne pas envoyer** supprime aussi les rapports en attente.
- Si votre serveur est plus ancien que la 0.13.0 ou injoignable, cliquez sur **Enregistrer**. Le rapport reste sur cet ordinateur, et on vous redemande quand un serveur peut le prendre.
- Un serveur accepte trois rapports par jour d’un même compte, et un seul le premier jour. Les autres partent plus tard d’eux-mêmes.
- **Rapports envoyés** donne leurs numéros pendant 90 jours. Avec un numéro, vous pouvez demander la suppression d’un rapport du site (section 4).

**Un compte de la page du navigateur** peut être amené ici avec son texte de compte.

**Ce qu’il ne fait pas encore :**

- LoRa et la radio bidirectionnelle se branchent au serveur, pas à cette partie.

## 7. L’application pour téléphone

> **L'application est nouvelle et n'a pas été beaucoup essayée sur de vrais téléphones. Si elle vous pose problème, la page du navigateur est là aussi.** Cette section décrit la version 0.10.0, avec une courte partie sur l’iPhone à la fin. Le propriétaire du projet a essayé la 0.8.0 sur ses propres appareils et indique qu’elle fonctionne. Ce retour est général : il ne confirme pas chaque fonction. Avec la 0.9.0, un rapport de problème envoyé à la main depuis un vrai téléphone est arrivé au serveur, puis à lockdown.chat. Le propriétaire indique aussi que les messages, et les appels audio et vidéo par le serveur, ont fonctionné entre deux vrais téléphones. Rien d’autre dans la 0.9.0 n’a encore de résultat sur un vrai téléphone. Sur un émulateur, la mise à jour de la 0.8.0 à la 0.9.0 a conservé le compte, et le rapport d’un plantage provoqué est arrivé à une version de test du serveur. Sur un émulateur, la 0.8.0 a été installée par-dessus la 0.7.0 et a conservé une discussion. Reliée à une version antérieure du programme pour ordinateur, elle a échangé des messages, d’anciens messages, des fichiers et un appel audio, un appareil a été retiré, un compte est revenu avec son code de récupération, et la réunion de deux comptes a été commencée puis arrêtée. Aucun résultat distinct à ce jour : la liaison avec Lockdown Chat 0.12.0 ou 0.13.0, et une réunion qui va au bout de ses 72 heures. Avec la 0.7.0, deux téléphones émulés sans serveur ont passé un appel audio et échangé une image et un fichier de 14 Mo, qui a repris après une interruption. Le verrouillage de la 0.6.0 s’y est ouvert avec le numéro et avec une empreinte simulée. Avec la 0.5.1, une demande d’aide y est allée de la publication à la fin avec le serveur 0.8.0, et l’arrêt n’a rien envoyé jusqu’à la réactivation. Avec la 0.4.0, ceci y a fonctionné aussi : un message vocal, une image et un appel audio. Une version antérieure a fonctionné directement entre deux vrais téléphones. Le relais, l’appareil photo et la qualité du son n’ont aucun résultat distinct sur de vrais appareils : testez-les donc vous-même avant de compter dessus. Les images sont les vrais écrans de l’application avec des données d’exemple.

Elle demande Android 8 ou plus récent. Elle ajoute à la page du navigateur : les notifications, votre position dans une demande d’aide, le Bluetooth, le radar, le relais des messages des voisins, les appels, Appuyer pour parler, et des moyens de connexion qui n’ont besoin d’aucun ordinateur.

Nouveau dans la 0.10.0 : l’application en arabe et en français, en plus de l’anglais. Nouveau dans la 0.9.0 : les rapports de problèmes. Nouveau dans la 0.8.0 : un compte sur plusieurs appareils, un code de récupération pour votre compte, et la réunion de deux comptes. Si vous avez une version antérieure, mettez-la à jour. Avec la 0.7.0, deux téléphones sur le même Wi-Fi peuvent s’appeler et s’envoyer des photos et des fichiers sans serveur. La version 0.6.0 a apporté un verrouillage de l’application, et les téléphones d’un même routeur qui se trouvent sans ordinateur. La version 0.5.1 a apporté un bouton qui arrête tout envoi et toute réception, un interrupteur pour chaque moyen de connexion, les noms des téléphones connectés par chaque moyen, et un message clair quand un appel ne peut pas démarrer. La version 0.5.0 a apporté les demandes d’aide et de secours, et des corrections de sécurité. La version 0.4 a apporté les demandes de message, « Qui peut m’écrire ? », le mode caché, un journal des appels, et le chiffrement de ce que l’application garde sur le téléphone.

### Installer hors des boutiques d’applications

**Propriétaire du serveur :** nommez le fichier de l’application `app.apk` et placez-le à côté du programme du serveur, ou à l’endroit indiqué sous **Mises à jour** sur la page **Réglages**. Le nom d’origine du fichier commence par `lockdown-chat-`. Téléchargez-la là où il y a Internet, depuis la [page Releases](https://github.com/Abdullahsm366/lockdown-chat/releases) du projet, sous `android-v0.10.0`. Un lien de téléchargement apparaît alors sur la page pour rejoindre.

<img src="images/fr/phone-apk.png" alt="Le lien de téléchargement de l’application sur la page pour rejoindre" width="260">

**Propriétaire du téléphone :**

1. Ouvrez la page du serveur et touchez **Télécharger l’application Android depuis ce serveur**.
2. Ouvrez le fichier depuis les notifications ou le dossier Téléchargements.
3. Si le téléphone le bloque, touchez Paramètres, autorisez les installations depuis cette source, puis revenez en arrière.
4. Touchez Installer.

Si vous avez une version antérieure, installez la nouvelle par-dessus. Vos messages et votre serveur restent. Cette façon de mettre à jour a fonctionné sur l’émulateur. Le premier démarrage chiffre vos anciens messages et fichiers.

**De téléphone à téléphone :** **Réglages** contient le bouton **Envoyer l’application à un téléphone proche**. Choisissez Quick Share ou Bluetooth. Les deux fonctionnent sans Internet. Cela n’a aucun résultat distinct entre deux vrais téléphones.

**Préparez le téléphone avant une coupure.** Le 30 septembre 2026, Google a commencé à vérifier l’identité des développeurs d’applications au Brésil, en Indonésie, à Singapour et en Thaïlande, et [prévoit d’élargir cela en 2027](https://android.gadgethacks.com/news/google-android-sideloading-restrictions-sept-30-explained/). Les fichiers APK téléchargés directement ne sont pas concernés pour l’instant. Si votre téléphone les bloque plus tard, les autoriser passe [par les options pour les développeurs, avec une attente de 24 heures](https://www.androidauthority.com/google-android-advanced-flow-sideloading-rollout-begins-3700073/). Une urgence n’en laisse pas le temps.

### Premier démarrage

<img src="images/fr/app-welcome.png" alt="L’écran de bienvenue" width="230"> <img src="images/fr/app-name.png" alt="Saisie d’un nom" width="230"> <img src="images/fr/app-permissions.png" alt="L’écran des autorisations" width="230">

1. Touchez **Commencer**, puis saisissez le nom que les gens verront.
2. Accordez les autorisations :

| Autorisation | Pourquoi | Si vous refusez |
|---|---|---|
| Appareils à proximité | Pour trouver des téléphones par Bluetooth | Aucun message par Bluetooth |
| Localisation | Android l’exige pour lister les réseaux Wi-Fi. L’application n’enregistre et n’envoie l’endroit où vous êtes que si vous l’ajoutez à une demande d’aide | Aucun réseau sur le radar |
| Notifications | Pour vous signaler les messages | Aucune alerte |
| Appareil photo | Demandé la première fois que vous scannez un code, prenez une photo ou passez un appel vidéo | Vous saisissez l’adresse du serveur à la main, et vos appels sont en audio seulement |
| Micro | Demandé au premier appel ou au premier Appuyer pour parler, et quand vous activez l’envoi par le son ou une radio avec un câble | Ni appels ni voix |
| Installation d’applications | Demandée à la première mise à jour depuis l’application | Vous installez la nouvelle version depuis la page du serveur |

3. Dans l’onglet **Réseau**, touchez **Rejoindre un serveur du quartier** et scannez le code.
4. Notez votre code de récupération. **Mes appareils et le code de récupération**, plus bas, montre où il se trouve.

**Vous avez déjà un compte ?** Ne touchez pas **Commencer**. Touchez **Le relier à mon compte sur un autre appareil** si l’autre appareil fonctionne, ou **J’ai un code de récupération** s’il est perdu. Les deux sont expliqués au même endroit.

Le premier écran vous dit aussi que chaque serveur garde un journal de sécurité pour son propriétaire (section 4).

Une notification permanente indique que Lockdown Chat fonctionne. C’est elle qui maintient la connexion quand l’application est en arrière-plan. Son bouton **Arrêter** est expliqué sous le radar.

### Radar

<img src="images/fr/app-radar.png" alt="Le radar" width="300">

Il montre ce que votre téléphone capte en ce moment. Plus c’est près du centre, plus le signal est fort, ce qui ne veut pas toujours dire plus proche. La position n’indique pas de direction.

| Forme | Signification |
|---|---|
| Losange avec une lettre | Une personne qui a l’application, reliée directement à vous |
| Petit cercle | Un réseau Wi-Fi |
| Petit losange vide | Un appareil Bluetooth sans l’application. Vous ne pouvez pas lui écrire |
| Carré avec une maison | Un serveur. S’il est sur votre réseau Wi-Fi, il apparaît dans la liste sous le radar sans force de signal |

- Touchez un nom pour voir son signal. Une personne a le bouton **Écrivez un message**. Un serveur a ses détails et le bouton pour rejoindre.
- La ligne **Les technologies de votre téléphone**, sous le radar, ouvre tous les moyens de connexion, expliqués plus bas.
- Les boutons **Toutes**, **Wi-Fi** et **Bluetooth** filtrent la liste.
- Les appareils apparaissent sous le nom qu’ils diffusent. Certains n’en ont pas.
- Si le haut de l’écran indique qu’un ordinateur du quartier **est à proximité, par Bluetooth**, touchez **Rejoindre** ou **Pas maintenant**. Rejoindre montre votre nom à toutes les personnes du réseau de cet ordinateur. L’application ne demande qu’une fois pour chaque ordinateur.
- Android actualise les réseaux Wi-Fi quatre fois au maximum toutes les deux minutes.

### Tout arrêter avec un seul bouton

<img src="images/fr/app-stop.png" alt="La question avant l’arrêt" width="230"> <img src="images/fr/app-stopped.png" alt="L’envoi et la réception sont arrêtés" width="230">

Nouveau dans la 0.5.1. **Arrêter**, en haut du radar, coupe tout envoi et toute réception, par tous les moyens de connexion. Le même interrupteur est dans **Réglages**, sous **Envoi et réception**, et il y a un bouton **Arrêter** dans la notification permanente.

- L’application demande d’abord. Un appel en cours prend fin.
- **Tant que c’est arrêté, rien ne vous parvient, pas même les demandes de secours,** et votre téléphone ne transmet rien pour les autres.
- Vous pouvez toujours lire et écrire. Ce que vous écrivez attend, et part quand vous touchez **Activer**.
- L’arrêt reste en place après un redémarrage du téléphone ou une mise à jour de l’application, jusqu’à ce que vous réactiviez vous-même. Une barre en haut de chaque page vous le rappelle.
- Cela n’éteint ni le Wi-Fi ni le Bluetooth du téléphone.

### Verrouiller l’application

<img src="images/fr/app-lock-off.png" alt="Activation du verrouillage" width="230"> <img src="images/fr/app-locked.png" alt="L’application verrouillée" width="230"> <img src="images/fr/app-lock-on.png" alt="Les réglages du verrouillage" width="230">

Nouveau dans la 0.6.0, et désactivé tant que vous ne l’activez pas. Il empêche une personne qui tient votre téléphone déverrouillé d’entrer dans l’application. Ce n’est pas un chiffrement de plus.

1. Ouvrez **Réglages**, puis **Verrouillage de l’application**, et touchez **Activer le verrouillage**.
2. Choisissez un numéro de 6 à 12 chiffres, et saisissez-le encore une fois. L’application refuse les numéros faciles à deviner, comme 123456.
3. Si vous le souhaitez, activez **Ouvrir avec l’empreinte ou le visage**. Il faut Android 10 ou plus récent, et sur beaucoup de téléphones seule l’empreinte fonctionne.
4. Sous **Verrouiller après avoir quitté l’application**, choisissez **Aussitôt**, 1, 5 ou 15 minutes.

> **Si vous oubliez le numéro et que l’empreinte ne fonctionne pas, personne ne peut ouvrir l’application.** Il faudrait la supprimer et recommencer, sans vos messages. Votre compte ne revient qu’avec son code de récupération : notez-le donc avant d’activer le verrouillage.

**Pendant qu’elle est verrouillée :**

- Tout continue d’arriver. Les notifications ne disent ni de qui cela vient ni ce que cela dit.
- Les appels sonnent et on peut y répondre, sans le nom de la personne qui appelle.
- Les voix en direct ne se lisent pas toutes seules. Elles attendent comme des messages. **Lire les voix en direct même verrouillé** change cela.
- Après 5 numéros incorrects, vous attendez 30 secondes, et plus longtemps après chaque nouvelle erreur, jusqu’à une heure.
- Si une empreinte ou un visage est ajouté sur le téléphone, l’application demande le numéro une fois.

**Demander du secours depuis l’écran de verrouillage.** Toute personne qui tient le téléphone peut toucher **Demande de secours** et envoyer une demande de secours ou médicale en votre nom, sans le numéro. C’est voulu, pour le cas où vous ne pourriez pas le faire vous-même. Elle va à tout le réseau. Si l’envoi était arrêté ou le mode caché activé, la page le dit d’abord, et l’envoi de la demande y met fin. Quand vous ouvrez l’application, elle vous dit ce qui a été envoyé.

<img src="images/fr/app-locked-rescue.png" alt="Une demande de secours depuis l’écran de verrouillage" width="230">

### Discussions et « Où est votre message ? »

<img src="images/fr/app-chats.png" alt="La liste des discussions" width="230"> <img src="images/fr/app-chat.png" alt="Une discussion privée" width="230"> <img src="images/fr/app-where.png" alt="Où est votre message" width="230">

Le bouton en forme de téléphone en haut de la liste ouvre le **Journal des appels**. Il contient vos 1000 derniers appels, reste sur votre téléphone, et vous pouvez supprimer un appel ou tous. Supprimer une discussion supprime aussi ses appels.

Touchez l’état sous un message que vous avez envoyé pour voir jusqu’où il est arrivé :

| État | Signification |
|---|---|
| Enregistré sur votre téléphone, pas encore envoyé | Il n’y a aucun chemin en ce moment. Il part de lui-même quand il en apparaît un |
| Sur le serveur du quartier, pas encore reçu | Il attend la personne sur le serveur |
| Transporté par un téléphone proche, pas encore reçu | En route à travers d’autres téléphones |
| Envoi par LoRa, pas encore reçu | Il part lentement par un appareil supplémentaire. Le nom du moyen est affiché |
| Reçu, ou par exemple Reçu par Bluetooth | Il est arrivé sur son téléphone. Nous ne savons pas si la personne l’a lu |
| Non remis. Touchez pour renvoyer | Sept jours ont passé et la personne ne l’a pas reçu. Touchez-le, puis touchez **Renvoyer** |

- **Numéro de sécurité :** le bouton en forme de cadenas en haut d’une discussion. Comparez-le face à face. **Bloquer** et **Supprimer la discussion de mon téléphone** s’y trouvent aussi.
- Le **Salon du quartier** de l’application est le **Salon public** de la page du navigateur. Il est public et non chiffré.

<img src="images/fr/app-room.png" alt="Le salon du quartier" width="230"> <img src="images/fr/app-network.png" alt="L’onglet Réseau" width="230"> <img src="images/fr/app-settings.png" alt="Réglages" width="230">

### Demandes de message, blocage et mode caché

<img src="images/fr/app-chats-request.png" alt="Une demande dans la liste des discussions" width="230"> <img src="images/fr/app-request.png" alt="Ce que dit la demande" width="230"> <img src="images/fr/app-hidden-mode.png" alt="Mode caché" width="230">

**Demandes de message.** Le premier message d’une nouvelle personne attend sous **Demandes de message** en haut de **Discussions**. Ouvrez-le et choisissez **Accepter**, **Refuser** ou **Bloquer**. Personne n’apprend votre choix.

- Tant que vous n’avez pas accepté, les liens, les images et les fichiers ne s’ouvrent pas, et les appels de cette personne ne sonnent pas.
- Jusqu’à 5 messages de chaque personne sont gardés, pendant 30 jours.
- Si l’application dit « Vous connaissez déjà quelqu’un qui s’appelle … », il s’agit d’une autre personne qui porte le même nom. Comparez le numéro de sécurité avant de lui faire confiance.
- Quand vous écrivez à une nouvelle personne, « Reçu » n’apparaît qu’après son accord.

**Qui peut m’écrire ?** Dans **Réglages**, choisissez **Tout le monde**, **Les nouvelles personnes après mon accord** (le choix d’origine) ou **Personne de nouveau**. Cela vaut pour les messages et les appels. Les personnes que vous avez acceptées vous joignent toujours.

**Bloqués et refusés**, dans **Réglages**, donne la liste de toutes les personnes que vous avez écartées, avec un bouton pour revenir en arrière.

**Mode caché**, dans **Réglages**, fait ceci :

- Les autres ne vous trouvent ni sur le radar ni dans la liste des membres, et vous paraissez absent aux personnes qui vous connaissent. Les personnes à qui vous écrivez ou que vous appelez voient votre nom.
- **Le propriétaire du serveur vous voit toujours**, et les serveurs voient à qui vous écrivez.
- Le Bluetooth et tous les moyens directs entre téléphones restent désactivés. Vous ne joignez les gens que par le serveur.
- Votre téléphone ne transmet pas les messages des voisins, ne sonne pas pour les appels (ils apparaissent comme manqués), et ne peut pas écrire dans le salon du quartier.
- Un serveur antérieur à la 0.7.0 ne connaît pas le mode caché. L’application vous demande avant de s’y connecter, car tout le monde vous y verrait.

### Demandes : aide et secours dans l’application

> **Une demande n’atteint ni une ambulance, ni les pompiers, ni aucune autorité.** Si vous pouvez les appeler, appelez d’abord. Personne ne peut promettre que quelqu’un viendra.

<img src="images/fr/app-help.png" alt="L’onglet Demandes" width="230"> <img src="images/fr/app-help-pick.png" alt="Les types de demande" width="230"> <img src="images/fr/app-help-form.png" alt="Rédaction d’une demande" width="230">

C’est une nouveauté de la version 0.5.0. L’onglet **Demandes**, au milieu, montre les demandes du quartier, la plus urgente en premier. Ce sont les mêmes demandes que dans la page du navigateur (section 6).

**Pour demander de l’aide :**

1. Ouvrez **Demandes** et touchez **Demander de l’aide**.
2. Choisissez le type : **Secours**, **Médical**, **Eau**, **Nourriture**, **Aide** ou **Général**.
3. Dites ce qui s’est passé, où, et combien de personnes sont concernées. Touchez **Ajouter la position de mon téléphone** si vous voulez aussi envoyer votre position. L’application ne l’envoie que si vous touchez ce bouton, et vous pouvez le toucher à nouveau pour la retirer.
4. Touchez **Publier maintenant**. Sans connexion, la demande reste sur votre téléphone et part dès qu’une connexion revient, Bluetooth compris.

**Tout le réseau peut lire la demande, le lieu, la position et votre nom. Elle ne peut pas être reprise.** Elle n’a besoin de l’accord de personne.

<img src="images/fr/app-help-theirs.png" alt="La demande de quelqu’un d’autre" width="230"> <img src="images/fr/app-help-offer.png" alt="Proposer son aide" width="230"> <img src="images/fr/app-help-offers.png" alt="Une proposition est arrivée" width="230">

**Pour aider quelqu’un :** ouvrez la demande, touchez **Je peux aider**, choisissez quand vous pouvez être là, et touchez **Envoyer**. Seule la personne qui a demandé le voit. Jusqu’à la fin de la demande, elle peut vous écrire et vous appeler, même si vous ne vous connaissiez pas. Touchez **Je ne peux pas** si vous changez d’avis.

**Quand une proposition arrive,** touchez **Quelqu’un arrive**, et le quartier voit « Quelqu’un a dit qu’il arrive ». Si la personne ne vient pas, touchez **Personne n’est venu**. Quand c’est fini, touchez **Terminer la demande**. Le lieu et les détails sont alors supprimés des téléphones qui les ont reçus, et l’application demande qui vous voulez garder dans vos discussions.

<img src="images/fr/app-help-coming.png" alt="Après avoir accepté une proposition" width="230"> <img src="images/fr/app-help-keep.png" alt="Qui garder dans vos discussions" width="230"> <img src="images/fr/app-help-sounds.png" alt="Sons d’alerte" width="230">

| État | Signification |
|---|---|
| Enregistré sur votre téléphone, pas encore envoyé | Elle part d’elle-même quand une connexion revient |
| Copiée sur 3 ordinateurs | Autant de serveurs l’ont. Cela ne veut pas dire que quelqu’un l’a lue |
| Personne n’a encore confirmé | Si vous pouvez aider, n’attendez pas les autres |
| Quelqu’un a dit qu’il arrive | La personne n’est pas encore arrivée. Vous pouvez toujours proposer votre aide |
| Sans nouvelles depuis … | La personne n’a pas dit que c’était fini. Elle n’est peut-être pas en mesure de répondre |

- **Sons d’alerte** s’ouvre par la cloche en haut de l’onglet. Les demandes de secours et médicales sonnent au départ, et les autres sont silencieuses. Toutes apparaissent quand même dans la liste.
- Le mode silencieux du téléphone s’applique toujours. Si le système ferme l’application, elle ne peut pas vous alerter.
- Vous pouvez avoir 3 demandes ouvertes. Terminez-en une avant d’en publier une quatrième.
- En mode caché, le bouton indique **Quitter le mode caché et publier**, car une demande montre votre nom. Si vous voulez vous cacher alors qu’une demande est ouverte, l’application propose de la terminer d’abord.
- Le salon du quartier montre une nouvelle demande sur une ligne. Touchez-la pour ouvrir la demande.
- **Masquer cette demande pour moi** retire une demande de votre téléphone seulement.
- Si la date du téléphone semble fausse, l’application vous demande l’heure avant de publier, car une demande avec une heure fausse pourrait être refusée.

Cela a été essayé sur un émulateur avec le serveur, de la publication à la fin. Le son de l’alerte et la position n’ont encore aucun résultat distinct sur un vrai téléphone.

### Si le serveur garde un registre

<img src="images/fr/app-record.png" alt="La question avant la connexion" width="230"> <img src="images/fr/app-signs.png" alt="Le signe permanent au-dessus des onglets" width="230">

Si le propriétaire note les appels et les appareils (section 4), l’application montre ce qui est noté avant de se connecter. **Accepter et se connecter** continue, et **Ne pas se connecter** s’en va. Tant que vous êtes connecté, le signe **Ce serveur note les appels** reste au-dessus des onglets. Touchez-le pour relire le texte.

### Appuyer pour parler

<img src="images/fr/app-talk.png" alt="Le panneau de voix" width="230"> <img src="images/fr/app-talking.png" alt="Pendant que l’on parle" width="230">

Cela fonctionne comme un talkie-walkie entre deux personnes dans une discussion privée. Cela ne fonctionne pas dans le salon du quartier.

1. Dans la discussion, touchez le micro à côté du champ de message. Le panneau de voix s’ouvre.
2. Maintenez le grand bouton, et commencez à parler après le signal sonore.
3. Levez le doigt pour envoyer. Ou glissez-le vers le haut puis levez-le pour annuler.
4. Le petit bouton à côté vous ramène au clavier.

- Un appui dure 30 secondes au maximum. Un appui de moins d’une seconde n’envoie aucun extrait.
- **L’autre personne vous entend en direct** pendant que vous parlez si vous êtes tous les deux connectés à un serveur avec la 0.3.0 ou plus récente, ou reliés par le même Wi-Fi avec tous les deux la 0.7.0, et si elle a autorisé votre voix. Sinon, la voix arrive comme un extrait dans la discussion, qu’elle écoute quand elle veut, même quand le seul chemin est le Bluetooth.
- **Pour entendre quelqu’un automatiquement :** touchez le cadenas en haut de sa discussion et activez **Écouter la voix automatiquement**. C’est désactivé pour tout le monde tant que vous ne l’activez pas : choisissez donc des personnes de confiance. Vous les entendez même quand l’application n’est pas à l’écran.
- Rien ne se lit tout seul quand le téléphone est en silencieux ou en vibreur, ou quand le volume multimédia est à zéro.
- Annuler ne peut pas reprendre ce qui a déjà été entendu en direct.
- Après un redémarrage du téléphone, ouvrez l’application une fois pour écouter à nouveau. Une notification vous le rappelle.
- La personne qui reçoit peut changer la vitesse de lecture d’un extrait. Les personnes dans le navigateur peuvent écouter les extraits mais pas en enregistrer.

Le seul résultat distinct à ce sujet vient de deux téléphones émulés. On ne sait pas encore à quelle vitesse le son arrive, ni sa qualité sur un vrai téléphone.

### Photos, vidéos et fichiers

<img src="images/fr/app-media.png" alt="Une image, un fichier et un extrait vocal dans une discussion" width="230"> <img src="images/fr/app-wifi-code.png" alt="Partage du Wi-Fi avec un code" width="230">

Le bouton **+** à côté du champ de message ouvre un menu : **Prendre une photo**, **Filmer une vidéo**, **Photos et vidéos**, **Fichier** et **Partager le Wi-Fi**.

- **Photos et vidéos :** l’application les réduit avant l’envoi si elles sont grandes, et retire le lieu de la prise de vue.
- **Fichier :** envoyé tel quel, avec tout ce qu’il contient. Une image choisie de cette façon garde le lieu de la prise de vue, si elle en a un.
- **La limite** est de 25 Mo. Si la connexion se coupe, l’envoi ou le téléchargement reprend là où il s’était arrêté.
- Ils passent par le serveur, qui les garde sept jours. Depuis la 0.7.0, dans une discussion privée, ils peuvent aussi aller directement à un téléphone sur le même Wi-Fi, comme l’explique la partie suivante. Ils ne passent ni par Bluetooth, ni par NFC, ni par radio. S’il n’y a encore aucun moyen, ils restent sur votre téléphone jusqu’à ce qu’il y en ait un.
- Par le serveur, une petite image dans une discussion privée, jusqu’à 1 Mo, se télécharge toute seule. Tout le reste se télécharge quand vous le touchez. Utilisez ensuite **Enregistrer sur le téléphone** ou **Ouvrir avec une autre application**.
- Tout le réseau peut ouvrir ce que vous envoyez dans le salon du quartier.

**Directement vers un téléphone sur le même Wi-Fi, sans serveur.** Les deux téléphones doivent avoir la 0.7.0, et être reliés par le routeur, un point d’accès ou Wi-Fi Direct (section 7, « Téléphones sur le même routeur »).

- Le fichier reste sur le téléphone de l’expéditeur. Gardez l’application ouverte sur les deux téléphones, sur le même Wi-Fi, jusqu’à ce qu’il arrive. Si le Wi-Fi se coupe, le transfert reprend là où il s’était arrêté.
- Si l’expéditeur supprime le message avant l’arrivée du fichier, celui-ci ne peut plus être téléchargé.
- Ce que les personnes que vous avez acceptées envoient de cette façon se télécharge tout seul, quel que soit son type : jusqu’à 25 Mo par fichier, et 100 Mo d’une même personne et 500 Mo de tout le monde par jour. L’application laisse aussi 1 Go libre sur le téléphone. Le reste attend que vous le touchiez, ou un autre jour.
- Pendant un appel, les fichiers attendent.
- Si vous êtes connecté à un serveur et que l’autre personne est sur son réseau, le fichier passe par le serveur comme avant.

### Partager un mot de passe Wi-Fi

1. Dans une discussion privée, touchez **+** puis **Partager le Wi-Fi**.
2. Saisissez le nom et le mot de passe du réseau, car Android ne laisse pas l’application lire celui qui est enregistré. Ou touchez **Le prendre depuis l’image d’un code** et choisissez une capture de l’écran de partage dans les paramètres Wi-Fi de votre téléphone.
3. Touchez **Afficher le code QR** pour qu’une personne à côté de vous le scanne avec l’appareil photo de n’importe quel téléphone, même sans cette application. Ou touchez **Envoyer à** et la personne le reçoit chiffré, avec un bouton **Rejoindre**.

Toute personne qui obtient le mot de passe, ou prend une photo du code, peut le transmettre. Le seul moyen de le reprendre est de le changer dans le routeur. Rejoindre depuis le code n’a aucun résultat distinct sur un vrai téléphone.

### L’onglet Réseau

Il montre le serveur auquel vous êtes connecté, combien d’autres personnes y sont, combien d’ordinateurs connus du quartier fonctionnent, les serveurs de votre réseau, et ceux que vous avez ajoutés. Vous pouvez saisir l’adresse d’un serveur au lieu de scanner, mais scanner est plus sûr, car la saisie fait confiance au premier serveur qui répond. L’application ne rejoint pas un serveur antérieur à la 0.4.3 par une adresse saisie.

Dans l’application, vous êtes la même personne sur tous les serveurs du quartier, contrairement au navigateur. Si votre serveur s’arrête, l’application est conçue pour se connecter d’elle-même à un autre serveur du même quartier qu’elle trouve sur le réseau Wi-Fi. Cela n’a pas été essayé entre de vraies maisons.

### Rejoindre un serveur trouvé par le téléphone

<img src="images/fr/app-server.png" alt="Un serveur trouvé par le téléphone, avec son numéro de contrôle" width="300">

Les serveurs proches apparaissent d’eux-mêmes sur le radar et dans l’onglet **Réseau**. Touchez-en un pour voir son adresse et son **numéro de contrôle**, qui compte vingt chiffres.

1. Comparez le numéro avec celui de l’ordinateur du propriétaire, sur la page **Réglages**.
2. S’ils sont identiques, saisissez le code d’accès si l’application le demande, et touchez **Rejoindre**.

Si vous scannez le code du serveur, vous n’avez pas besoin de comparer le numéro.

| Ce que vous voyez | Ce que cela signifie |
|---|---|
| Votre serveur, vu ici | Un serveur que vous avez déjà rejoint |
| Nouveau pour ce téléphone | Vous ne l’avez pas rejoint. Comparez d’abord le numéro |
| Capté par Bluetooth, pas sur votre Wi-Fi | Rejoignez le réseau Wi-Fi où il se trouve, et il apparaît de lui-même |
| Attention : peut-être une copie | Un autre serveur porte le même nom, ou un serveur que vous connaissez a un certificat différent. Ne le rejoignez pas avant d’avoir demandé à son propriétaire |
| Un réseau Wi-Fi marqué « Peut-être le réseau d’un serveur » | Son nom ressemble à ceux que les serveurs diffusent. Un nom ne prouve rien |

### Mettre à jour l’application sans Internet

<img src="images/fr/app-update.png" alt="La carte de mise à jour. Le numéro 0.9.1 est un exemple" width="230">

Quand une version plus récente de l’application arrive au serveur, une carte « La version … est disponible » apparaît sur le radar et dans **Réglages**.

1. Touchez **Télécharger et installer**. Si le téléchargement est interrompu, il reprend là où il s’était arrêté.
2. La première fois, Android veut que vous autorisiez l’application à installer des applications. Touchez **Ouvrir l’autorisation**, accordez-la, revenez en arrière, et touchez **Installer**.
3. Acceptez quand Android vous le demande. Vos messages restent.

- Rien n’est installé sans votre accord, et l’application refuse tout fichier qui ne vient pas de ses auteurs.
- La mise à jour arrive au serveur par un fichier `lockdown-update-` (section 4), ou par un téléphone qui l’a reçue dans une autre maison. Placer un fichier `app.apk` à la main permet aux gens de le télécharger depuis la page du serveur, mais ne fait pas apparaître cette carte.
- La première mise à jour qui arrive de cette façon est postérieure à la 0.3.0. Elle n’a été essayée que sur un émulateur Android 11.

### Mes appareils et le code de récupération

Nouveau dans la 0.8.0. Ouvrez **Réglages**, puis **Mes appareils**.

<img src="images/fr/app-devices.png" alt="Mes appareils" width="230"> <img src="images/fr/app-link-start.png" alt="Relier un appareil" width="230"> <img src="images/fr/app-link-code.png" alt="Le code pour relier" width="230">

**Un compte sur plusieurs appareils.** Un compte a un appareil principal et jusqu’à quatre autres, comme ce téléphone et un ordinateur Windows avec Lockdown Chat. Les messages et les appels arrivent sur tous, et ce que vous écrivez sur n’importe lequel part en votre nom.

Les deux appareils doivent être sur le même serveur, avec la version 0.11.0 ou plus récente. Le nouvel appareil ne doit pas encore avoir de compte. S’il en a un, réunissez plutôt les deux comptes.

1. Sur l’appareil qui a votre compte, touchez **Relier un autre appareil**. Sur un ordinateur, c’est **Relier un appareil** sous **Mon compte**.
2. Sur le nouvel appareil, choisissez la liaison à son premier démarrage : **Le relier à mon compte sur un autre appareil** sur un téléphone, ou **Oui, sur un autre appareil** sur un ordinateur. Un nouveau téléphone liste les serveurs de votre Wi-Fi. Choisissez celui où se trouve l’autre appareil.
3. Sur l’un des deux, choisissez d’afficher un code. Scannez-le avec l’autre, ou saisissez-y ses 8 lettres et chiffres. Peu importe lequel l’affiche.
4. Chaque appareil affiche six chiffres. Saisissez-les sur l’autre quand il le demande. Après trois essais incorrects, l’opération s’arrête, et vous recommencez.
5. Sur le nouvel appareil, vérifiez le nom du compte, et confirmez.

> Un appareil relié lit et écrit en votre nom. Ne montrez jamais le code à quelqu’un d’autre, et ne reliez qu’un appareil que vous avez en main.

- **Les anciens messages** ne viennent pas d’eux-mêmes. Pendant les 7 premiers jours, l’appareil principal peut envoyer **Les 30 derniers jours** ou **Tout**. Gardez l’application ouverte pendant l’envoi.
- **Retirer un appareil :** sur l’appareil principal, touchez **Supprimer** à côté de lui, puis touchez à nouveau. Il ne reçoit plus rien de nouveau et reçoit l’ordre d’effacer le compte. S’il est volé ou éteint, ce qu’il contient déjà peut y rester.
- Quand un appareil est ajouté, un avis reste affiché un jour. Si ce n’était pas vous, retirez l’appareil aussitôt.
- **L’appareil principal** est celui qui a eu le compte en premier. Lui seul relie et retire des appareils, et lui seul affiche le code de récupération. Un appareil relié a besoin de lui pour joindre les personnes dont l’application ne connaît pas encore les comptes à plusieurs appareils.
- Les serveurs et les personnes qui y sont peuvent apprendre combien d’appareils a votre compte.

**Le code de récupération.** Il rend votre compte si le téléphone est perdu ou cassé : les gens vous reconnaissent toujours comme la même personne. **Vos messages ne reviennent pas.**

<img src="images/fr/app-recovery.png" alt="Le code de récupération" width="230"> <img src="images/fr/app-recover.png" alt="Récupérer le compte" width="230">

1. Touchez **Afficher le code**. L’application demande d’abord son propre verrouillage, ou celui du téléphone. Sans l’un ni l’autre, elle n’affiche pas le code.
2. Écrivez les 56 lettres et chiffres sur papier, et touchez **Je l’ai noté**. L’application n’enregistre pas le code écrit et ne l’envoie jamais.
3. **Sur un nouveau téléphone**, touchez **J’ai un code de récupération** sur le premier écran, saisissez-le, et touchez **Récupérer mon compte**. L’application se ferme et se rouvre, et demande votre nom.

> Toute personne qui a le code peut écrire et lire en votre nom, et personne ne peut l’annuler. Gardez-le comme de l’argent. Ne le prenez pas en photo et ne l’envoyez à personne. Si l’ancien téléphone fonctionne encore, ne l’utilisez plus avec ce compte. Pour utiliser les deux, reliez-les.

**Réunir deux comptes.** Si ce téléphone et un autre appareil ont chacun un compte, les deux peuvent n’en faire qu’un.

<img src="images/fr/app-merge.png" alt="Réunir deux comptes" width="230">

1. Désactivez le mode caché sur les deux, et connectez-les au même serveur. Le compte qui rejoint l’autre ne doit avoir aucun appareil relié.
2. Sur les deux, touchez **Réunir deux comptes**. Sur l’un, choisissez **Ce compte reste**, sur l’autre **Ce compte rejoint l’autre**.
3. Continuez avec le code et les chiffres, comme pour relier, et confirmez.

- La réunion prend effet après 72 heures au plus tôt, et plus tard si un appareil ou le serveur est éteint. D’ici là, chaque appareil peut toucher **Arrêter la réunion**.
- **Après cela, c’est irréversible.** Les gens voient une seule personne, avec le nom du compte qui reste.
- Toutes les personnes du serveur peuvent apprendre que les deux comptes appartiennent à la même personne.

### Réglages

| Option | Ce qu’elle fait |
|---|---|
| **Nom** | Changez-le et touchez **Enregistrer le nom** |
| **Mes appareils** | Les appareils reliés, le code de récupération, et la réunion de deux comptes. Expliqué plus haut |
| **Qui peut m’écrire ?** | Tout le monde, les nouvelles personnes après votre accord, ou personne de nouveau |
| **Bloqués et refusés** | Les personnes que vous avez écartées, avec un bouton pour revenir en arrière |
| **Journal des appels** | Vos 1000 derniers appels, gardés sur ce téléphone seulement |
| **Envoi et réception** | Arrête tout, ou le réactive. Expliqué sous le radar |
| **Verrouillage de l’application** | Un numéro, et une empreinte ou un visage si vous le souhaitez. Expliqué après le radar |
| **Mode caché** | Expliqué plus haut. Tant qu’il est activé, les deux options suivantes n’apparaissent pas |
| **Montrer mon nom aux personnes proches** | Quand cette option est désactivée, le Bluetooth normal s’arrête complètement, en envoi comme en réception. C’est la même chose que l’interrupteur **Bluetooth Low Energy** dans **Les technologies de votre téléphone**. Elle ne cache pas votre nom au serveur, et n’éteint pas ce que vous avez activé vous-même dans **Les technologies de votre téléphone**. Tant qu’elle est activée et que **Wi-Fi sans ordinateur** l’est aussi, tout le monde sur votre Wi-Fi voit votre nom |
| **Relayer les messages des autres** | Votre téléphone transporte les messages des voisins et ne peut pas lire ceux qui sont privés. Activé d’origine. Consomme plus de batterie |
| **Couper toutes les voix** | Rien ne se lit tout seul. Les autres ne sont pas prévenus |
| **Parler en deux touches** | Touchez pour commencer et touchez pour envoyer, au lieu de maintenir |
| **Langue** | Anglais, arabe ou français. Au départ, l’application suit le téléphone |
| **Les technologies de votre téléphone** | Un interrupteur pour chaque moyen de connexion. Expliqué après ce tableau |
| **Rapports de problèmes** | Signalez une erreur au propriétaire de votre serveur. Expliqué plus bas |
| **Envoyer l’application à un téléphone proche** | Donne le fichier de l’application à un autre téléphone sans Internet |
| **Politique de confidentialité** et **Conditions d’utilisation** | Vous pouvez les lire dans l’application sans Internet |

Une ligne vers la fin de la page indique si ce que garde l’application est chiffré. Si elle dit que la mise à jour n’a pas pu se terminer, libérez de l’espace et redémarrez l’application.

### Signaler un problème depuis l’application

Nouveau dans la 0.9.0. L’application note ses propres erreurs sur le téléphone. Vous pouvez en envoyer un rapport au propriétaire de votre serveur, qui doit avoir le serveur 0.13.0 ou plus récent.

<img src="images/fr/app-crash-line.png" alt="La ligne affichée quand l’application s’est fermée toute seule" width="230"> <img src="images/fr/app-report.png" alt="Un rapport avant son envoi" width="230"> <img src="images/fr/app-problems.png" alt="Les choix, et les rapports que vous avez envoyés. Les noms et les numéros sont des exemples" width="230">

1. Ouvrez **Réglages**, puis **Rapports de problèmes**, et touchez **Signaler un problème**. Si l’application s’est fermée toute seule, une ligne en bas le propose au démarrage suivant.
2. Écrivez ce qui s’est passé, si vous le souhaitez. N’écrivez ni noms ni adresses.
3. Lisez ce qui est sous **Voici exactement ce qui est envoyé**. On y trouve l’erreur, la version de l’application, et le modèle et le système du téléphone. On n’y trouve ni messages, ni noms, ni clés, ni adresses, ni lieu.
4. Désactivez **Peut aussi aller au site du projet** si seul le propriétaire de votre serveur doit le recevoir.
5. Vérifiez le nom du serveur après **Va au serveur**, et touchez **Envoyer**. Le rapport ne va à aucun autre serveur.

| Choix | Ce qu’il fait |
|---|---|
| **Me demander** | Le choix de départ. Rien ne part avant que vous touchiez **Envoyer** |
| **Envoyer automatiquement** | Un rapport par jour au maximum, sans note et sans vous le montrer d’abord, et seulement au serveur auquel vous êtes connecté quand vous faites ce choix |
| **Ne pas envoyer** | Les erreurs restent sur le téléphone jusqu’à 30 jours. Les rapports en attente sont supprimés. Vous pouvez toujours signaler vous-même un problème |

- **Sans serveur qui accepte les rapports,** touchez **Garder comme brouillon**. Il reste sur le téléphone jusqu’à 30 jours, et l’application redemande quand il y en a un.
- **Rapports envoyés** garde leurs numéros pendant 90 jours. Avec un numéro, vous pouvez demander la suppression d’un rapport du site (section 4, qui dit aussi qui peut lire les rapports).
- Un serveur accepte trois rapports par jour d’un même compte, et un seul le premier jour. Les autres partent plus tard d’eux-mêmes.

### Les technologies de votre téléphone : se connecter sans ordinateur

<img src="images/fr/app-technologies.png" alt="Les technologies de votre téléphone" width="230"> <img src="images/fr/app-more-ways.png" alt="Autres moyens de connexion" width="230"> <img src="images/fr/app-hotspot.png" alt="Point d’accès depuis votre téléphone" width="230">

Ouvrez cette page depuis la ligne sous le radar ou depuis **Réglages**. Depuis la 0.5.1, chaque moyen a son propre interrupteur, et un moyen désactivé n’envoie, ne reçoit et ne cherche rien. Le passage par un serveur et le Bluetooth Low Energy sont activés au départ, et depuis la 0.6.0 **Wi-Fi sans ordinateur** aussi sur une nouvelle installation. Tout le reste est désactivé tant que vous ne l’activez pas, et doit être activé sur les deux téléphones. Votre choix est conservé. Ensuite, vous écrivez dans vos discussions comme d’habitude, et l’application choisit elle-même le chemin.

- **Utiliser seulement celui-ci**, sous un moyen, désactive tous les autres. **Revenir à l’habituel : serveur et Bluetooth seulement** l’annule. Le moyen du routeur revient aussi, sauf si vous l’aviez désactivé vous-même.
- **Connectés maintenant** montre les noms des personnes que votre téléphone joint par ce moyen. « Activé » seul signifie qu’il cherche, pas que quelqu’un est là.
- Moins il y a de moyens activés, moins de messages et de demandes d’aide vous parviennent. Les appels, les photos et les fichiers demandent le passage par un serveur, ou les deux téléphones sur le même Wi-Fi.
- Si tous les moyens sont désactivés, un signe au-dessus des onglets le dit. Touchez-le pour en choisir un.

> **Aucun résultat sur de vrais téléphones n’est noté pour chacun de ces moyens, et aucun n’a été essayé avec une vraie radio.** Entre deux téléphones émulés, ceci a fonctionné : le même réseau sans serveur, avec un appel audio, une image et un fichier dans la 0.7.0, Wi-Fi Direct, le point d’accès, et le Bluetooth classique. LoRa et le modem radio ont fonctionné avec des appareils imités. Ceux-ci n’ont jamais fonctionné entre deux appareils : Wi-Fi Aware, NFC, le mode longue portée du Bluetooth, LoRa par Bluetooth ou USB, et l’envoi par le son. Testez ce dont vous avez besoin avant de compter dessus.

**Ceux-ci fonctionnent tout seuls une fois activés :**

| Moyen | Comment l’utiliser |
|---|---|
| Wi-Fi sans ordinateur | Les téléphones d’un même routeur se trouvent entre eux. Activé sur une nouvelle installation, voyez plus bas |
| Wi-Fi Direct | Activez-le sur les deux téléphones Android et gardez-les proches. Ils peuvent mettre environ une minute à se trouver |
| Wi-Fi Aware | De même. Si vous voyez « Absent de ce téléphone », votre téléphone ne le prend pas en charge |
| Bluetooth classique | Se connecte tout seul à un téléphone que vous avez déjà associé. Avec un nouveau téléphone, l’un de vous touche **Rendre mon téléphone visible 2 minutes**, et l’autre touche **Chercher des téléphones** puis le nom du téléphone |
| Bluetooth longue portée | Les deux téléphones doivent le prendre en charge |

<img src="images/fr/app-router-ask.png" alt="La question après une mise à jour" width="230">

**Téléphones sur le même routeur.** Beaucoup de foyers ont un routeur et pas d’ordinateur. Les téléphones qui y sont connectés peuvent s’écrire et s’envoyer des extraits vocaux, sans serveur ni Internet. Depuis la 0.7.0, ils peuvent aussi passer des appels audio et vidéo et s’envoyer des photos et des fichiers.

- Pour les appels, les photos et les fichiers, les deux téléphones doivent avoir la 0.7.0, et être reliés directement, pas à travers un troisième téléphone. Avec une version Android antérieure, vous n’échangez que des messages et des extraits vocaux. L’application iPhone a aussi ce moyen, depuis la 0.4.5, tant qu’elle est ouverte. Il n’a pas été essayé entre un iPhone et un téléphone Android.
- Il en va de même entre deux téléphones sur le point d’accès d’un téléphone, ou reliés par Wi-Fi Direct ou Wi-Fi Aware. Cela ne fonctionne ni par Bluetooth, ni par NFC, ni par radio.
- Quand cela fonctionne, vous voyez « Possible maintenant par ce Wi-Fi : discussion, appels, photos et fichiers » en touchant la personne sur le radar. Le texte sous l’interrupteur ne mentionne encore que les textes et les extraits vocaux.
- Sur une nouvelle installation, depuis la 0.6.0, ce moyen est activé dès le départ. Si vous mettez à jour depuis une version antérieure, une carte sur le radar vous le demande une fois : **Activer** ou **Non, laisser désactivé**.
- **Votre nom est visible de toutes les personnes sur le même Wi-Fi, même dans un café.** Désactivez ce moyen sous **Les technologies de votre téléphone**, ou utilisez le mode caché.

Les états sont **Désactivé**, **Démarrage**, **Activé**, **Autorisation nécessaire** (touchez pour l’accorder), **Le Wi-Fi est désactivé** ou **Le Bluetooth est désactivé** (activez-le sur le téléphone), et **Démarrage impossible** (réessayez).

### Autres moyens, qui commencent par un geste de votre part

Ouvrez-les avec le bouton **Autres moyens de connexion** en bas de la page **Les technologies de votre téléphone**.

<img src="images/fr/app-hand.png" alt="Transporter des messages à la main" width="230"> <img src="images/fr/app-lora.png" alt="LoRa" width="230"> <img src="images/fr/app-walkie.png" alt="Talkies-walkies" width="230">

**Point d’accès depuis votre téléphone.** Touchez **Ouvrir le point d’accès** et un code apparaît. Sur l’autre téléphone, ouvrez la même page, touchez **Rejoindre le point d’accès d’un autre téléphone**, et dirigez l’appareil photo vers le code. Sur certains téléphones, le Wi-Fi du quartier se déconnecte pendant que le point d’accès est ouvert. Il consomme aussi plus de batterie : fermez-le donc quand vous avez fini.

**Mettre deux téléphones en contact.** Ouvrez la page sur les deux téléphones et placez-les dos à dos. Si rien ne démarre, déplacez lentement l’un d’eux. Ce qui n’est pas terminé continue la fois suivante.

**Transporter des messages à la main.** Pour porter des messages à un endroit qu’aucun réseau n’atteint :

- **Avec des codes à l’écran :** touchez **Afficher les codes** et choisissez la personne. L’autre téléphone touche **Scanner les codes** et filme votre écran jusqu’à ce que ce soit fini. S’il manque des codes, activez **Plus lentement**. Cela convient à quelques messages pour une seule personne.
- **Avec un fichier :** touchez **Enregistrer un fichier**, et déplacez le fichier `messages.lockdown` sur une clé USB ou une carte mémoire. L’autre personne l’ouvre avec **Ouvrir un fichier**. Le fichier contient tous les messages de votre téléphone qui sont encore en route, y compris ceux qu’il relaie pour les autres.
- Les messages privés sont chiffrés dans le fichier et les codes. Toute personne qui les obtient peut lire les messages du salon du quartier.

**Par le son.** Deux téléphones dans une même pièce, texte seulement. Montez le volume multimédia et choisissez le même type sur les deux téléphones : **Audible**, le plus fiable dans le bruit, ou **Presque silencieux**, avec des sons aigus que la plupart des gens n’entendent pas. Touchez ensuite **Activer** et gardez l’application ouverte à l’écran. Vos paroles ne sont pas enregistrées.

**LoRa.** Chaque côté a besoin d’un appareil Meshtastic. L’autre côté peut être un téléphone ou un serveur du quartier.

1. Choisissez votre région dans l’appareil une fois, avec l’application Meshtastic. L’appareil n’envoie rien avant cela.
2. Choisissez l’appareil dans la liste s’il utilise le Bluetooth, branchez-le en USB et autorisez-le, ou saisissez son adresse s’il est sur le Wi-Fi.
3. Écrivez dans vos discussions comme d’habitude. S’il n’y a pas de chemin plus rapide, le message part par l’appareil, et le haut de la discussion indique « Texte seulement, par LoRa ».

Un message privé prend environ 15 secondes ou plus (calculé, pas mesuré). Il n’y a ni extraits vocaux, ni fichiers, ni appels.

**Talkies-walkies.** Pour les radios analogiques (FM) seulement, pas les numériques, et texte seulement. Saisissez votre indicatif, puis choisissez un **Câble audio** entre le téléphone et la radio, avec l’émission déclenchée par la voix (VOX) activée sur celle-ci, ou un **Modem** radio par Bluetooth ou sur le réseau. Avec le câble, l’application doit rester à l’écran.

### Comment fonctionne le relais

Si un ami est hors de portée à la fois du Wi-Fi et du Bluetooth de votre téléphone, un troisième téléphone transporte le message et le remet quand il passe près de votre ami ou d’un serveur. Un message traverse 7 téléphones au maximum et reste valable 7 jours. Aucune heure d’arrivée n’est garantie, car cela dépend des déplacements des gens. Plus il y a de personnes qui utilisent l’application, plus les chances augmentent.

### La première application iPhone

C’est une version de test, la 0.6.0, en anglais, en arabe et en français. Elle demande iOS 26 et un iPhone 11 ou plus récent.

- **Elle a :** la connexion à un serveur, le salon du quartier, les discussions privées, le suivi de chaque message, les fichiers jusqu’à 25 Mo, les messages vocaux, les appels, Appuyer pour parler, le radar, le relais, les demandes de message, le blocage, le mode caché, un journal des appels, l’avis sur le registre des appels, les demandes d’aide et de secours, un bouton qui arrête tout envoi et toute réception, un interrupteur pour le serveur et un pour le Bluetooth, un verrouillage de l’application avec un numéro, Face ID ou Touch ID, les appels, photos et fichiers sans serveur entre téléphones sur le même Wi-Fi, et **Mes appareils** avec la liaison, le code de récupération et la réunion de deux comptes, et les rapports de problèmes. Le verrouillage fonctionne à peu près comme celui décrit plus haut, demande de secours comprise, et il n’y a aucun moyen d’entrer si vous oubliez le numéro et que le visage ou l’empreinte ne fonctionne pas. Un iPhone relié ne reçoit pas les anciens messages. Ce que l’application garde sur le téléphone est chiffré.
- **Le radar** ne montre que le Bluetooth et les ordinateurs de votre propre réseau, car un iPhone ne laisse pas les applications lister les réseaux Wi-Fi proches.
- Le système met l’application en pause après que vous l’avez quittée : les messages attendent donc sur le serveur jusqu’à ce que vous l’ouvriez.
- **L’installation** se fait hors de l’App Store d’Apple et demande une signature d’un compte Apple. Une signature d’un compte gratuit expire après 7 jours, et la renouveler demande Internet : ne comptez donc pas dessus seule pendant une longue coupure.

Elle a fonctionné dans le simulateur d’iPhone avec le vrai serveur. La liaison n’a été essayée que dans des tests, pas avec un vrai ordinateur. Il n’y a encore aucun résultat sur un vrai iPhone, et le Bluetooth, Face ID et Touch ID n’y ont pas été essayés. Elle n’est pas sur la page Releases.

## 8. Appels

<img src="images/fr/app-call-in.png" alt="Un appel entrant" width="230"> <img src="images/fr/app-call-voice.png" alt="Un appel passé à l’audio" width="230"> <img src="images/fr/app-call-chat.png" alt="La connexion est trop faible pour l’audio" width="230">

Les appels se font entre deux personnes qui ont toutes les deux l’application Android 0.2.0 ou plus récente ou l’application iPhone, ou Lockdown Chat pour Windows, et qui sont toutes les deux connectées à un serveur du quartier. Depuis Android 0.7.0, deux téléphones Android sur le même Wi-Fi peuvent aussi s’appeler sans serveur (section 7, « Téléphones sur le même routeur »). S’il y a aussi un serveur, l’appel peut y passer quand la liaison directe se coupe. Les appels ne fonctionnent ni depuis le navigateur, ni par Bluetooth, NFC ou radio, ni dans le salon du quartier. Un iPhone ne sonne que tant que l’application est ouverte ou juste après que vous l’avez quittée.

1. Ouvrez la discussion privée. Touchez le bouton du téléphone pour l’audio ou celui de la caméra pour la vidéo.
2. L’autre téléphone sonne pendant 45 secondes. La personne choisit **Accepter**, **Audio seulement** ou **Refuser**.
3. Si elle ne répond pas, elle voit « Appel manqué » dans la discussion, avec un bouton **Appeler**.

L’appel change de lui-même selon la qualité du chemin entre vous :

| Niveau | Quand |
|---|---|
| **Vidéo** | Le chemin est rapide et stable |
| **Audio + texte** | Le chemin suffit pour l’audio. La vidéo revient s’il s’améliore |
| **Texte** | Le chemin est trop faible pour l’audio. Continuez à écrire sur le même écran. L’audio revient s’il s’améliore |

Vous pouvez choisir vous-même un niveau plus bas, par exemple pour économiser la batterie. Sous les niveaux, vous voyez le chemin de l’appel de maison en maison, avec le temps de chaque liaison en millisecondes (ms). Un nombre plus petit est meilleur. En bas se trouvent la coupure du micro, le haut-parleur et, dans un appel vidéo, le changement de caméra.

<img src="images/fr/app-no-call.png" alt="Pourquoi un appel ne peut pas démarrer" width="230">

**Si un appel ne peut pas démarrer,** les boutons du téléphone et de la caméra sont gris. Touchez-en un et l’application dit pourquoi : votre téléphone n’est pas connecté à un serveur et l’autre personne n’est pas sur le même Wi-Fi, l’autre personne n’est pas sur le réseau du quartier, vous avez désactivé le passage par un serveur, ou vous avez tout arrêté. Si vous êtes tous les deux proches l’un de l’autre, elle propose **Appuyer pour parler**, qui fonctionne sans serveur.

Depuis Android 0.4.0, un appel ne se termine pas quand un téléphone passe à un autre Wi-Fi, ou à un autre serveur du quartier. Sur l’émulateur, la connexion est revenue 7 à 17 secondes après le Wi-Fi.

> **Les appels audio et vidéo par le serveur ont fonctionné entre deux vrais téléphones avec Android 0.9.0, indique le propriétaire du projet.** Les appels sans serveur n’ont encore aucun résultat sur de vrais téléphones. Le début et la fin d’un appel ont été essayés sur un émulateur Android, et 30 secondes de vidéo et de voix sont passées par le serveur en dehors de l’émulateur. Un appel audio sans serveur a fonctionné entre deux émulateurs dans la 0.7.0. Un appel vidéo sans serveur, et un appel par Wi-Fi Direct, n’ont pas été essayés. La qualité du son, le retour du son après une coupure, et la sonnerie quand l’application est fermée, ne sont pas encore connus. Convenez des messages comme principal moyen de vous parler, et considérez les appels comme un plus.

## 9. Relier les ordinateurs d’un quartier

Chaque serveur copie les messages des autres : il n’y a donc pas d’ordinateur principal dont la panne arrêterait le quartier.

### Relier

1. Sur le premier serveur, ouvrez la page **Voisins**, puis **Mon voisin veut me rejoindre**, et copiez la clé.
2. Sur chacun des autres ordinateurs, ouvrez **Voisins**, puis **Je veux rejoindre mon voisin**, saisissez la clé et cliquez sur **Rejoindre le réseau**.
3. Attendez une demi-minute. Les ordinateurs d’un même réseau se trouvent entre eux.
4. Si l’un n’apparaît pas, ouvrez **Un ordinateur n’apparaît pas ?** et saisissez son adresse.
5. Comparez la ligne « 3 ordinateurs du quartier sur 3 fonctionnent en ce moment » avec le nombre que vous attendez.

La clé seule ne suffit pas. Les ordinateurs doivent pouvoir se joindre, par un routeur, un câble ou un appareil sur le toit (section 10).

### Au moins deux voisins pour chaque serveur

<img src="images/fr/diagram-ring.png" alt="Une chaîne de maisons se rompt quand l’une s’éteint, un anneau non" width="620">

Si votre maison n’est reliée qu’à un seul voisin et que cet ordinateur s’éteint, vous êtes coupé du quartier. La page de gestion vous en avertit. Deux voisins chacun ne suffisent pas non plus si le quartier se divise en deux groupes séparés : assurez-vous donc qu’il y a plus d’un chemin entre ses extrémités.

Un ordinateur qui revient après une coupure de courant reçoit de lui-même ce qu’il a manqué, dans la limite de la durée de conservation des messages.

### Un plan pour 500 maisons et 50 ordinateurs

1. Commencez avec trois maisons voisines, et essayez pendant une semaine.
2. Choisissez une personne pour garder la clé du réseau et une liste des noms et adresses des serveurs.
3. Décidez ensemble qui peut rejoindre, librement ou avec un code, pour tous les serveurs.
4. Ajoutez des maisons de la plus proche à la plus éloignée, et vérifiez le nombre après chacune.
5. Éteignez exprès un ordinateur du milieu, et vérifiez que les messages passent toujours entre les deux extrémités.

## 10. Brancher des amplificateurs de portée à l’ordinateur et au routeur

La meilleure installation pour chaque maison participante se compose de deux appareils séparés : un sur le toit qui relie les maisons, et un point d’accès extérieur auquel se connectent les téléphones. Les deux utilisent un câble. La carte Wi-Fi d’un ordinateur ne suffit pas pour un quartier.

<img src="images/fr/diagram-boosters.png" alt="Comment l’appareil du toit, le point d’accès et l’ordinateur se branchent au routeur" width="680">

### Étapes

1. Branchez l’ordinateur à un port LAN du routeur, par câble.
2. Placez le point d’accès extérieur en hauteur et branchez-le à un port LAN par câble réseau. Beaucoup sont alimentés par ce même câble, grâce à un adaptateur PoE.
3. Réglez-le en mode point d’accès (Access Point) et non en mode routeur, pour que les téléphones et l’ordinateur restent sur un seul réseau.
4. Donnez-lui un nom de réseau clair comme `Block-Chat`, et utilisez le 2,4 GHz, qui porte plus loin que le 5 GHz.
5. Branchez aussi l’appareil du toit à un port LAN, et dirigez-le vers la maison d’en face. Le 5 GHz lui convient, avec une vue bien dégagée.
6. Si la page de gestion demande sur quel réseau sont les téléphones, choisissez celui du routeur, puis scannez le code avec un téléphone connecté au point d’accès extérieur.

### Les réglages importants du routeur

| Réglage | Valeur | Pourquoi |
|---|---|---|
| Isolation AP ou isolation des clients | Désactivée | Quand elle est activée, les téléphones ne peuvent pas joindre l’ordinateur |
| Réseau invité | Ne l’utilisez pas | Il isole en général les appareils |
| DHCP | Un seul appareil distribue les adresses sur un réseau | Deux provoquent des conflits d’adresses |
| Adresse fixe pour l’ordinateur du serveur | Réservez-la dans les réglages DHCP | Si l’adresse change, les affiches ne fonctionnent plus, les serveurs reliés par adresse perdent la liaison, et les personnes qui utilisent le navigateur ne retrouvent leur compte qu’avec un texte de compte enregistré ou quand l’ancienne adresse revient |

Un ordinateur qui a plusieurs cartes réseau peut servir lui-même de pont : le câble vers l’appareil du toit, le Wi-Fi vers les téléphones de la maison. Le serveur fait passer les messages entre les deux côtés même si les réseaux sont séparés.

### Ce qui n’aide pas

- **Un répéteur domestique bon marché** convient à un coin de la maison, pas à un quartier.
- **Un amplificateur de puissance** permet à un téléphone de voir le réseau alors que sa réponse n’arrive jamais. Placez l’antenne plus haut ou ajoutez un autre point d’accès.
- **Les chiffres sur l’emballage** ne servent pas à planifier. Essayez la portée avec un téléphone ordinaire à l’endroit réel.

> **Sécurité :** ne travaillez pas sur un toit seul, ni sous la pluie ou dans le vent, et gardez les antennes loin des lignes électriques. Faites installer et mettre à la terre le mât par un technicien.

## 11. Se préparer à une coupure de courant et d’Internet

Chaque appareil du chemin a besoin de courant : l’ordinateur, le routeur, le point d’accès, l’appareil du toit et les adaptateurs PoE. Si l’un s’éteint, le chemin est coupé.

### Calculer la batterie

Additionnez la puissance des appareils en watts, d’après leurs étiquettes ou un wattmètre, puis divisez la capacité de la batterie par ce total :

heures ≈ capacité de la batterie (wattheures) × 0,85 ÷ puissance totale (watts)

Exemple : une batterie de 500 Wh avec des appareils qui consomment 50 W dure environ huit heures et demie. Le 0,85 est une estimation des pertes de conversion. Un Raspberry Pi ou un ordinateur portable consomme en général moins qu’un ordinateur de bureau et dure donc plus longtemps.

### Avant une coupure

- [ ] Le serveur fonctionne, et a été essayé avec Internet débranché.
- [ ] **Démarrer avec l’ordinateur et le garder éveillé** est activé, et a été essayé en redémarrant l’ordinateur.
- [ ] L’adresse de l’ordinateur est réservée dans le routeur.
- [ ] L’affiche est imprimée, avec l’adresse et le code d’accès.
- [ ] Les voisins ont rejoint au moins une fois, et leurs noms apparaissent.
- [ ] Les personnes qui utilisent le navigateur ont enregistré leur texte de compte, et celles qui ont Android ont installé l’application.
- [ ] Vous avez comparé les numéros de sécurité avec les personnes qui comptent pour vous.
- [ ] Ce guide est enregistré sur votre appareil, et le programme du serveur est sur une clé USB.
- [ ] Les appareils sont sur une batterie ou un onduleur, testé en coupant le courant.

### Pendant une coupure

1. Vérifiez les voyants du routeur et du point d’accès, puis la page de gestion.
2. Ouvrez **Demandes** dans la page de gestion et cherchez les personnes qui ont besoin d’aide.
3. Écrivez dans le salon public que le serveur fonctionne, et quand vous pensez que la batterie sera vide.
4. Si le routeur tombe en panne, utilisez **Wi-Fi diffusé par l’ordinateur**.
5. Si la batterie est faible, arrêtez le serveur avec son bouton avant qu’elle soit vide. Les messages sont enregistrés sur le disque.
6. Préférez le texte aux fichiers.
7. Quand le courant revient, vérifiez que l’ordinateur est allumé et que le programme du serveur est ouvert. Si vous avez activé le démarrage automatique, quelqu’un doit quand même ouvrir une session sur l’ordinateur.

Économisez la batterie du téléphone en baissant la luminosité de l’écran. Dans l’application Android, vous pouvez désactiver **Relayer les messages des autres**, mais cela réduit les chances que les messages des voisins arrivent.

## 12. Résoudre les problèmes

### Un téléphone n’ouvre pas la page

Essayez dans cet ordre :

1. Le téléphone est sur le même réseau que le serveur, et pas sur le réseau invité.
2. Coupez un moment les données mobiles. Certains téléphones quittent un Wi-Fi sans Internet.
3. L’adresse commence par `http://` et non `https://`, et contient le numéro après les deux-points s’il est affiché.
4. Si la question « Sur quel réseau sont les téléphones ? » apparaît sous le code, le réseau choisi est bien celui du téléphone.
5. Windows traite le réseau comme privé, et le pare-feu autorise le programme.
6. L’isolation AP est désactivée dans le routeur.
7. Désactivez tout VPN sur le téléphone et l’ordinateur.

### Autres problèmes

| Problème | Que faire |
|---|---|
| Aucune fenêtre du programme sous Windows | Normal. Relancez-le pour ouvrir la page de gestion |
| « Le contact avec le serveur est perdu » | Relancez le programme, et vérifiez que l’ordinateur ne s’est pas mis en veille |
| « Rouvrez le programme » dans Lockdown Chat | Sa page ne s’ouvre que depuis le programme. Double-cliquez sur le programme, et une nouvelle page s’ouvre |
| Lockdown Chat s’est ouvert, et je veux la page de gestion du serveur | Ce sont deux programmes. Ouvrez Lockdown Server, ou saisissez `http://localhost:7480/admin` dans le navigateur de l’ordinateur du serveur |
| J’ai oublié le code PIN ou le mot de passe de la page de gestion | Cliquez sur **Je l’ai oublié** et saisissez le code de récupération (section 4) |
| **Visage ou empreinte** ne peut pas être activé | Activez d’abord le code PIN ou le mot de passe. Configurez Windows Hello ou Touch ID dans le système, et utilisez Chrome ou Edge. Cela ne fonctionne pas sous Linux |
| La page dit que l’ordinateur n’est sur aucun réseau | Connectez-le au routeur par câble ou en Wi-Fi |
| « Le code d’accès est incorrect » | Le code a changé. Scannez le nouveau. Bloquer quelqu’un le change aussi |
| La page ne sonne pas pour une demande d’aide | Gardez-la ouverte avec l’écran allumé, touchez-la une fois, sortez le téléphone du mode silencieux, et vérifiez **Sons d’alerte** |
| « Ce serveur a refusé votre demande » | Essayez un autre serveur du quartier |
| « L’horloge de votre appareil est fausse » | Réglez la date et l’heure du téléphone |
| Application : elle dit que l’horloge de votre téléphone et celle du serveur ne correspondent pas | Vérifiez la date et l’heure sur le téléphone et sur l’ordinateur du serveur |
| Application : « A envoyé un contenu que cette version ne peut pas ouvrir » | Mettez votre application à jour. La version 0.1.0 affiche cela pour un fichier, un message vocal ou un réseau Wi-Fi |
| Application : elle dit que ce serveur est trop ancien pour être rejoint par son adresse en toute sécurité | Scannez le code du serveur au lieu de saisir son adresse, ou demandez à son propriétaire de le mettre à jour |
| Les boutons d’appel, le bouton **+** ou le micro n’apparaissent pas | Le seul chemin entre vous en ce moment ne transporte que du texte, comme LoRa. Ils reviennent quand vous vous connectez à un serveur ou que la personne se rapproche. Les appels demandent un serveur, ou les deux téléphones sur le même Wi-Fi |
| Un fichier est indiqué comme étant sur l’autre téléphone | Il vient directement du téléphone de l’expéditeur. Ouvrez l’application sur les deux téléphones, sur le même Wi-Fi. Si elle dit « L’autre téléphone ne l’a plus », demandez à la personne de le renvoyer |
| « Impossible d’appeler en ce moment » | Lisez la ligne en dessous. Les appels demandent un serveur auquel vous êtes tous les deux connectés, ou les deux téléphones sur le même Wi-Fi avec Android 0.7.0. Écrivez un message, et il attendra la personne, ou utilisez Appuyer pour parler si vous êtes proches |
| Une barre en haut dit que tout est arrêté et que rien n’est envoyé ni reçu | Touchez **Activer** dans la barre du haut |
| Un signe dit que tous les moyens de connexion sont désactivés | Touchez le signe, et activez le passage par un serveur et le Bluetooth |
| La connexion est trop faible pour l’audio | Continuez à écrire. L’audio revient de lui-même si le chemin s’améliore |
| Un fichier est arrêté en chemin et la ligne dit qu’il continuera de lui-même | L’envoi du fichier a été interrompu. Gardez l’application ouverte et rapprochez-vous du Wi-Fi |
| Le micro ne s’est pas ouvert | Fermez l’autre application qui l’utilise, et vérifiez l’autorisation du micro |
| Je n’entends pas quelqu’un automatiquement | Activez **Écouter la voix automatiquement** derrière le cadenas en haut de sa discussion, montez le volume multimédia, et sortez le téléphone du mode silencieux. Vérifiez **Couper toutes les voix** dans les Réglages |
| Application : j’ai oublié le numéro du verrouillage | Essayez l’empreinte ou le visage. Si cela ne fonctionne pas, le seul moyen est de supprimer l’application et de recommencer, sans vos messages. Votre compte revient avec son code de récupération (section 7) |
| Application : trop de numéros incorrects | Attendez la fin du délai affiché. Redémarrer le téléphone ne le raccourcit pas |
| Application : « Attention : peut-être une copie » | Ne rejoignez pas. Comparez le numéro de contrôle avec le propriétaire du serveur, ou scannez son code |
| Application : elle dit que les messages de ce téléphone ne sont pas encore chiffrés | Le téléphone est plein. Libérez de l’espace et redémarrez l’application |
| Application : « Vos données ne peuvent pas être ouvertes » | Le téléphone a perdu la clé qui protège les données de l’application. Les messages ne peuvent pas être récupérés. Recommencez, et récupérez votre compte avec son code de récupération si vous l’aviez noté (section 7) |
| Application : « Non relié » | Lisez la ligne en dessous. Les deux appareils doivent être sur le même serveur, et le serveur doit avoir la version 0.11.0 ou plus récente. Recommencez ensuite |
| Application : le code de récupération n’est pas accepté | Un des groupes est mal saisi ou manque. Les espaces, les tirets et les minuscules n’ont pas d’importance |
| J’ai écrit à quelqu’un et « Reçu » n’apparaît pas | Si vous êtes nouveau pour cette personne, elle n’a pas encore accepté votre demande. On ne vous dit pas si elle refuse |
| Application : « Android ne l’a pas installée » | Votre version actuelle fonctionne toujours. Réessayez, ou téléchargez l’application depuis la page du serveur |
| Application : le fichier de mise à jour était endommagé ou ne vient pas des auteurs, et a été supprimé | Téléchargez-le à nouveau. Si cela se reproduit, prévenez le propriétaire du serveur |
| Un moyen des **Technologies de votre téléphone** est « Activé » mais la personne n’apparaît pas | Regardez **Connectés maintenant** sous le moyen. S’il ne nomme personne, activez le même moyen sur son téléphone aussi, rapprochez-vous, et vérifiez que vous avez tous les deux accordé l’autorisation |
| « Ce navigateur ne peut pas le lire » ou « Ce son ne peut pas être lu » | Mettez à jour le téléphone et le navigateur. Si c’est un fichier, enregistrez-le et ouvrez-le avec une autre application |
| « La messagerie a été ouverte dans une autre page » | Le compte est ouvert dans une deuxième page. Fermez-la et rechargez |
| Mes discussions ont disparu du navigateur | Ouvrez exactement l’adresse que vous utilisiez avant. Si l’adresse de l’ordinateur a changé, lui redonner l’ancienne ramène votre compte et vos messages. Si les données du navigateur ont été effacées, les messages ne peuvent pas être récupérés. Le compte ne revient que si vous aviez gardé son texte (section 6) |
| « Ce n’est pas un fichier de mise à jour de Lockdown Chat, ou il est endommagé » | Choisissez le fichier `lockdown-update-` tel que téléchargé, sans le décompresser, ou téléchargez-le à nouveau |
| « Cette mise à jour a été modifiée ou ne vient pas des auteurs de Lockdown Chat » | N’utilisez pas le fichier. Téléchargez-le depuis la page Releases elle-même |
| L’adresse en `.local` ne s’ouvre pas | Utilisez l’adresse en chiffres, ou scannez le code |
| Les serveurs des voisins n’apparaissent pas | Vérifiez que la clé est la même, puis saisissez l’adresse sous **Un ordinateur n’apparaît pas ?** |
| « clé de réseau différente » à côté d’une adresse | Un des deux ordinateurs a une autre clé |
| « Windows masque les réseaux proches » | Cliquez sur le bouton affiché et autorisez la localisation pour les applications de bureau |
| « Le Wi-Fi est désactivé sur cet ordinateur » | Activez-le dans les réglages du système, puis cherchez à nouveau |
| « La carte Wi-Fi de cet ordinateur ne peut pas diffuser de réseau » | Utilisez un routeur, ou le point d’accès des paramètres de Windows |
| LoRa : « Aucune région n’est réglée sur la radio » | Choisissez votre région une fois dans l’application Meshtastic |
| LoRa ou radio bidirectionnelle : « La radio ne répond pas » | Vérifiez qu’elle est branchée et qu’aucun autre programme ne l’utilise, comme l’application Meshtastic. Sous Linux, vérifiez le groupe `dialout` (section 4) |
| Le Bluetooth ne fonctionne pas | Activez le Bluetooth de l’ordinateur dans le système. Le serveur réessaie de lui-même, et le reste fonctionne |
| « L’espace réservé aux fichiers est plein, ou vous avez atteint votre limite du jour » | Attendez, ou envoyez du texte. Les limites sont dans la section 14 |
| Application : elle dit que le certificat de ce serveur a changé | C’est peut-être un imposteur. Demandez au propriétaire, puis scannez à nouveau le code |

Si rien n’aide, envoyez un rapport de problème (section 4 pour le serveur, section 6 pour Lockdown Chat sur un ordinateur, section 7 pour l’application Android). Les journaux techniques des 5 derniers démarrages se trouvent aussi dans le dossier de données : `server.log`, `server.log.1` et ainsi de suite, aucun n’ayant plus de 30 jours. Le programme ne les envoie jamais. Ils peuvent contenir des adresses réseau et des noms de dossiers : lisez-les donc avant de les envoyer à quelqu’un.

## 13. Confidentialité et sécurité

| Qui | Ce qu’il voit |
|---|---|
| Le destinataire | Tout votre message privé |
| Les propriétaires des serveurs du quartier | Qui a écrit à qui, quand, et à peu près combien. Pas le texte des messages privés |
| Le propriétaire de votre serveur, dans le journal de sécurité | Qui a rejoint, qui a été bloqué, et les connexions refusées avec leur adresse IP. Gardé 30 jours |
| Le propriétaire de votre serveur, si le registre des appels est activé | Qui a appelé qui, quand et combien de temps, en audio ou en vidéo, ainsi que l’adresse IP, l’adresse MAC, le modèle, le système et la version de l’application pour chaque connexion. Gardé 30 jours, et on vous demande d’abord |
| Tout le réseau | Votre nom, les messages et les fichiers du salon public, et vos demandes d’aide avec le lieu que vous avez écrit, et la position de votre téléphone si vous l’avez ajoutée |
| La personne qui a demandé de l’aide | Votre proposition d’aide, avec votre nom. Les autres ne la voient pas |
| Toute personne qui relaie votre message | L’expéditeur, le destinataire et l’heure. Pas le texte |
| Toute personne à portée de LoRa, d’une radio bidirectionnelle ou de l’envoi par le son | Les noms, les messages du salon public, et qui écrit à qui. Pas le texte des messages privés |
| Toute personne qui obtient un fichier de messages transportés à la main, ou filme ses codes | La même chose. Pas le texte des messages privés |
| Le propriétaire de votre serveur, si vous envoyez un rapport de problème | Le rapport, sans votre nom |
| L’auteur de ce projet | Rien, sauf les rapports de problèmes qu’une personne a accepté d’envoyer et que le propriétaire de son serveur transmet. Il n’y a ni serveur central ni suivi |

- Un serveur annonce aussi son nom et son adresse aux personnes qui n’ont pas rejoint. Il n’annonce jamais le nom d’un membre ni un message, et depuis la version 0.10.1 il n’annonce pas non plus le nom de l’ordinateur.
- Lockdown Chat pour Windows garde vos messages chiffrés sur le disque. La clé est attachée à votre compte Windows. Toute personne qui a votre code de récupération peut utiliser votre compte. Les serveurs et les personnes à qui vous écrivez peuvent voir combien d’ordinateurs vous y avez reliés.
- Depuis le serveur 0.10.1, la page du navigateur retire le lieu, l’heure et l’appareil des images avant de les envoyer. La section 6 donne les exceptions.
- Un message ne peut pas être repris une fois envoyé.
- Terminer une demande d’aide efface son lieu et ses détails des pages qui la montrent. Les serveurs peuvent garder la première copie jusqu’à l’expiration des messages.
- Réfléchissez avant d’écrire dans le salon public où vous êtes, ou que votre maison est vide.
- Tout ce que le serveur enregistre est chiffré sur le disque de son ordinateur, depuis la version 0.7.0. Cela protège contre le vol du disque sous Windows. Sur Mac et Linux, la clé est dans le même dossier : activez donc aussi le chiffrement de disque du système lui-même.
- L’application Android chiffre ce qu’elle garde sur le téléphone depuis la version 0.4.0. La page du navigateur ne le fait pas.
- Verrouillez votre téléphone. Toute personne qui l’ouvre peut lire vos messages, sauf si vous avez activé le verrouillage de l’application (section 7).
- Quand **Wi-Fi sans ordinateur** est activé, l’application Android montre votre nom à toutes les personnes sur le même Wi-Fi.
- **Le dossier de données contient les clés du serveur. Ne l’envoyez à personne.** La section 4 montre comment déplacer le serveur vers un autre ordinateur.

Les messages privés sont chiffrés avec HPKE, qui utilise X-Wing (X25519 et ML-KEM-768) et AES-256-GCM, et la clé change chaque semaine. Chaque message est signé avec Ed25519.

La politique de confidentialité et les conditions d’utilisation du projet donnent les détails. Chaque personne est responsable du respect des règles de son pays.

## 14. Limites et options avancées

| Limite | Valeur |
|---|---|
| Taille d’un fichier | 25 Mo |
| Fichiers par personne | 200 Mo par jour |
| Tous les fichiers d’un serveur | 2 Go |
| Durée pendant laquelle un serveur garde les messages et les fichiers | 7 jours |
| Personnes connectées en même temps à un serveur | 1000 (la limite du programme ; un routeur en supporte en général bien moins) |
| Membres d’un quartier | 5000 |
| Messages du salon public | 10 par minute et par personne |
| Demandes d’aide ouvertes | 3 par personne, 500 sur un serveur |
| Texte d’une demande d’aide | 80 octets pour le lieu et 240 pour les détails. Une lettre sans accent compte pour un octet, une lettre accentuée pour deux |
| Messages en attente pour une personne hors ligne | 5000, dont 500 au maximum d’un même expéditeur |
| Fichiers des nouveaux venus | 500 Mo par jour, partagés entre toutes les personnes qui ont rejoint depuis moins d’un jour depuis la même adresse |

Ces options s’adressent aux personnes qui lancent le programme depuis la ligne de commande :

| Option | Ce qu’elle fait |
|---|---|
| `-keep-days 7` | Pendant combien de jours les messages sont gardés |
| `-data folder` | Où se trouve le dossier de données |
| `-port 7480` | Le port pour les navigateurs |
| `-tls-port 7443` | Le port pour l’application et les autres serveurs |
| `-port80=false` | Ne pas utiliser le port 80 (l’adresse courte sans numéro) |
| `-discovery=false` | Ne pas annoncer ce serveur ni en chercher d’autres. Désactive aussi l’adresse fixe |
| `-no-browser` | Ne pas ouvrir la page de gestion au démarrage |

Si vous réglez le pare-feu à la main, autorisez TCP 80, 7480 et 7443, et UDP 5353 et 47655 pour la découverte automatique et l’adresse fixe, à l’intérieur du réseau local. Pour que Lockdown Chat écrive directement entre ordinateurs sans serveur, autorisez aussi TCP 47654 et UDP 47653.

Le dossier de données :

- Windows : `%AppData%\LockdownChatServer`
- Mac : `~/Library/Application Support/LockdownChatServer`
- Linux : `~/.config/LockdownChatServer`

Lockdown Chat pour Windows garde ses données dans un dossier à part : `%AppData%\LockdownChat`.

---

© 2026 Abdullah sm · Lockdown Chat est un logiciel à code source ouvert, sous licence GPL-3.0
