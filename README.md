# SewaChat

SewaChat est une messagerie Android qui échange des textes et des photos par SMS, sans Internet.

- Une photo part en aperçu de 9 SMS environ. Le destinataire peut ensuite demander la version nette.
- Les messages sont chiffrés entre les deux téléphones. Un code de 24 chiffres, à comparer de vive voix, garantit l'identité du contact.
- Des SMS perdus en route ne bloquent pas une photo : quelques SMS de secours la reconstituent.
- Le nombre de SMS est affiché avant chaque envoi.
- Les paramètres contiennent une mesure des performances du téléphone et de la liaison SMS avec un contact.

## Installer

1. Téléchargez `SewaChat.apk` depuis la page [Releases](../../releases) sur chacun des deux téléphones (Android 8 ou plus récent).
2. Ouvrez le fichier et acceptez l'installation. Android peut avertir que l'application ne vient pas du Play Store.
3. Autorisez les SMS au premier lancement. Si ce choix est grisé : réglages de l'application, menu en haut à droite, « Autoriser les paramètres restreints ».
4. Touchez « Nouveau message », puis invitez votre correspondant. Il doit accepter l'invitation.

Les SMS sont ceux de votre forfait et sont facturés par votre opérateur.

## Organisation du code

| Module | Rôle |
|---|---|
| `protocole` | Découpage, correction des pertes, chiffrement, reprise. Kotlin pur, sans Android. |
| `codec` | Compression des photos en AV1, avec libaom. |
| `transport` | Envoi et réception des SMS. |
| `app` | Écrans, base de données et fonctionnement en arrière-plan. |

L'APK est compilé et vérifié par GitHub Actions à chaque envoi de code. Une étiquette `v*` publie une version.

## Licences des composants

Voir [LICENCES.txt](app/src/main/assets/LICENCES.txt), aussi inclus dans l'APK.
