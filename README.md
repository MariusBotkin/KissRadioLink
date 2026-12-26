# KISS Radio Link 0.4.0 (plugin ATAK-CIV 5.9.0)

Positions, chat, messages privés, marqueurs et alertes ATAK par radio : modems KISS (Bluetooth,
USB, réseau) et radios Motorola MOTOTRBO (réseau IP de la radio).

> **Vente interdite.** Une partie du code dérive de BTECH Relay, sous licence MIT avec Commons
> Clause : vendre ce plugin, ou un service qui repose surtout sur lui, est interdit.
> Voir « Origine et licences ».

## Installer

Prendre l'APK du dossier `apk/`, compilé et signé par tak.gov, pour ATAK-CIV **5.9.0** seulement.
L'installer, relancer ATAK, puis charger le plugin.

## État

Version d'essai, sans garantie. Ne pas compter dessus pour la sécurité des personnes.

- Vérifié avec de vraies radios : chat ATAK en FM entre une AnyTone 878UVII Plus et une Baofeng
  DM-32.
- Pas encore confirmé : réception des points entre ces deux radios depuis la 0.3.3, nouvelle
  interface de la 0.4.0, DMR entre DM-32, Motorola, et toutes les autres radios du tableau.
- Le noyau (trames, chiffrement, réparation, formats Motorola) est testé sur ordinateur.

## Compiler

    git archive --prefix=KissRadioLink/ -o KissRadioLink-0.4.0-ATAK-5.9.0.zip HEAD

Envoyer ce zip sur tak.gov. Pour une autre version d'ATAK, changer `ext.ATAK_VERSION` dans
`app/build.gradle`.

## Radios

| Radio | Liaison à choisir | Réglage sur la radio |
|---|---|---|
| AnyTone 878UVII Plus, firmware d878-cfw | `ELET_AGHF_LE…` (Bluetooth LE) | Bluetooth On, TNC Mode On, puis BLE TX On si le menu existe (à refaire après chaque redémarrage). Canal FM simplex. |
| AnyTone 878 par câble USB | Radio USB | TNC Mode On |
| Baofeng DM-32UV, firmware avec KISS | Câble série (câble de programmation, pas l'USB-C de charge) | KISS on USB. Avec DM32-M6OER : Tools > Data link > KISS on USB : Data |
| BTECH UV-PRO, VR-N76, GA-5WB, AT-D890UV, Kenwood TH-D74/D75 | Bluetooth classique, après appairage | KISS TNC On |
| TIDRADIO TD-H9 | Bluetooth LE | APRS Switch On, FM large |
| Ailunce HA2, Mobilinkd, PicoAPRS | Bluetooth LE | KISS TNC On |
| Quansheng K1 / K5 V3 (F4HWN) | Radio USB | application KISS TNC ouverte |
| Dire Wolf, TNC réseau | TNC réseau, `adresse:8001` | |
| Motorola MOTOTRBO avec données IP (DP4601e, DP4801...) | Motorola MOTOTRBO, Bluetooth ou USB | Voir plus bas |

## Motorola MOTOTRBO

1. CPS : un identifiant DMR différent par radio, même canal numérique, CAI Network 12, et les
   données dirigées vers le Bluetooth ou l'USB (Forward to PC).
2. Téléphone : appairer la radio, puis activer « Accès Internet » pour elle dans les réglages
   Bluetooth d'Android.
3. Réglages du plugin, liste des radios : `1001` (téléphone en Bluetooth), `1002/usb` (téléphone
   en USB), `1003/gps` (radio seule, suivie par son GPS). Ne pas mettre sa propre radio.

Les données partent radio par radio : chaque radio de la liste ajoute une émission. À réserver
aux petits groupes. Le chiffrement propre à Motorola se règle dans le CPS et s'ajoute au nôtre.

## Sécurité

Ligne Sécurité, dans la carte de la radio, réglage identique sur tous les téléphones :

| Mode | Lisible par tous | Protégé contre les faux messages | Où |
|---|---|---|---|
| En clair | oui | non | bandes amateur, avec BTECH Relay ou UV-CORE |
| Amateur signé | oui | oui | bandes amateur |
| Privé AES-256 | non | oui | fréquences où le chiffrement est permis, jamais en bande amateur |

- Utilise « Créer une clé au hasard ». Partage-la en personne, puis compare le code de contrôle.
- Les téléphones doivent être à l'heure, à 15 minutes près : c'est ce qui bloque les trames
  enregistrées puis rejouées.
- Restent visibles même en mode privé : l'identifiant de la station, l'heure d'envoi, la
  longueur des trames, et le fait que quelqu'un émet, donc sa direction.
- Un téléphone perdu donne la clé : il faut la changer partout.
- La clé est rangée dans le coffre matériel d'Android, jamais en clair dans les préférences.

Technique : clé par PBKDF2-HMAC-SHA256 (310 000 tours), une sous-clé par station, AES-256-GCM ou
HMAC-SHA256, sceau de 96 bits, 25 octets de plus par trame. Voir `proto/Vault.java`.
Ce code n'a pas été audité par un tiers.

## DM-32 par câble (firmwares RadioFoundry)

Deux choix à la connexion, avec le même câble de programmation et un adaptateur OTG :

| Choix | Pour parler à | Fréquences |
|---|---|---|
| DM-32 en DMR | d'autres DM-32 en DMR avec ce plugin | celles du canal, dans les bandes de la radio |
| DM-32 en FM (KISS) | 878, BTECH et autres radios KISS | celles que le firmware accepte en KISS : 144-148, 222-225, 420-450 MHz |

Le plugin ne bloque aucune fréquence : il rappelle seulement quand elle n'est pas amateur en
Europe, ou quand le mode Privé est utilisé sur une fréquence amateur. L'utilisateur doit avoir
le droit d'émettre sur la fréquence choisie.

« Régler la radio » envoie la fréquence et, en DMR, le code couleur, le slot et le groupe. Les
réglages vont dans le VFO, les canaux enregistrés ne sont pas modifiés. Ils doivent être les
mêmes sur toutes les radios. En DMR, chaque radio doit déjà avoir son propre identifiant DMR.

À la connexion, le journal dit ce qui bloque. « Test radio » dit si la radio a vraiment émis.
Le mode DMR et le réglage automatique ont été testés avec des radios simulées seulement.

## Envoyer un point

Touche le point, « Envoyer », puis diffuse à tous ou choisis un contact joint par radio. Dans les
deux cas il part sur l'air et toutes les stations le reçoivent. Un point simple tient en une trame.
Ce format court demande la 0.3.3 des deux côtés : BTECH Relay et UV-CORE ne le lisent pas. Les
dessins partent encore en plusieurs trames, au format commun.

## Rien reçu ?

Touche « Test réception », puis « Test radio » sur l'autre téléphone dans les 30 secondes. Le
journal dit où la trame se perd : sur l'air, dans la radio ou dans le plugin. Deux téléphones avec
le même indicatif et le même numéro se masquaient l'un l'autre jusqu'à la 0.3.1. Maintenant, celui
qui le remarque change de numéro et l'écrit dans le journal.

## AnyTone 878 (firmware d878-cfw)

Le code à 8 caractères donné par le flasheur, saisi dans Réglages, permet au plugin de lire l'état
de la radio et de dire pourquoi elle n'émet pas. « Régler la radio » crée ou met à jour un canal
« ATAK » (FM simplex, 25 kHz, puissance moyenne) dans la zone affichée et le choisit. « TNC Mode »
doit être coupé pendant ce réglage. Ensuite, sur la radio : « TNC Mode », puis « BLE TX », que le
firmware interdit d'activer à distance. Ce réglage a été testé avec une radio
simulée, pas une vraie.

## Ajouter le réglage d'une autre radio

Écrire une classe `link/Examiner` (voir `Doctor` pour la DM-32 et `AnytoneDoctor` pour la 878), puis
la choisir dans `RadioLink.open()`. Sans elle, « Régler la radio » affiche les étapes à la main.

## Premier essai

1. Réglages (touche avec l'indicatif, en haut à droite) : ton indicatif, et un SSID
   différent sur chaque téléphone. L'indicatif doit être le même que celui programmé dans la DM-32, sinon elle refuse d'émettre.
2. Les deux radios sur la même fréquence, sans décalage relais.
3. Connecter une radio, puis « Test radio ». L'autre téléphone affiche « Test reçu de … ».
4. Puis « Envoyer ma position », un message dans All Chat Rooms, un message privé au contact apparu.
5. Seulement ensuite, activer un mode de sécurité.

L'envoi automatique de position est coupé au départ. Points, dessins, chat et alertes partent par
défaut.

## Limites

- Pas encore de relais de proche en proche, ni de chat de groupe.
- Une radio ne sert qu'un plugin à la fois. Déconnecte RadioLink, UV-CORE ou BTECH Relay avant.
- Un marqueur de plus de 2 ko environ, une fois compressé, n'est pas envoyé.
- La réparation des morceaux perdus et l'accusé des messages privés demandent KISS Radio Link
  des deux côtés.

## Tester le noyau

    javac -d out app/src/main/java/com/kisslink/plugin/proto/*.java tests/ProtoTest.java
    java -cp out ProtoTest

## Origine et licences

- Format des paquets : BTECH Relay (darksteal), compatible aussi avec UV-CORE (atakmaps).
  Leur licence, MIT avec Commons Clause, **interdit de vendre** un produit qui en dérive.
- Motorola : TrboTAK (CloudRF), MIT.
- DMR par le câble : classes PPP et IPv4 de rf-atak-plugin (johnmeissner), MIT, dans `rfdl/`.
- USB série : usb-serial-for-android (mik3y), MIT, déplacé dans `usbserial/`.
- AnyTone 878 : protocole de réglage d'après anytone878_kitchen (MadCamel), MIT.
- Compilation : modèle de plugin du SDK ATAK.

Textes complets dans `licenses/`.
