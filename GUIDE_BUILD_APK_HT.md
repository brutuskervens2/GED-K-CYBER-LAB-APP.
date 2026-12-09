# GED-K CYBER LAB — Build APK sou Android

ZIP sa a gen pwojè Android orijinal la ansanm ak yon workflow GitHub Actions pou konstwi APK la.

## Etap yo sou telefòn Android

1. Louvri GitHub nan Chrome epi konekte sou kont ou.
2. Kreye yon nouvo repository (repo) ki rele `GED-K-CYBER-LAB-APP`.
3. Chwazi **Add file → Upload files**. Dekonprese ZIP sa a anvan; telechaje tout fichye ak dosye ki anndan li nan repo a (pa telechaje ZIP la kòm yon sèl fichye).
4. Peze **Commit changes**.
5. Nan repo a, ouvri **Actions**.
6. Chwazi workflow **Build GED-K Cyber Lab APK**, peze **Run workflow**.
7. Lè li fini ak yon mak vèt, ouvri egzekisyon an epi desann nan **Artifacts**.
8. Telechaje `GED-K-Cyber-Lab-debug-APK`, dekonprese li, epi ouvri `app-debug.apk` pou enstale.

Si Android mande pèmisyon, aktive **Autoriser l'installation d'applications inconnues** pou Chrome oswa aplikasyon Files la.

## Enpòtan
- Sa se yon APK debug pou teste/installe sou telefòn; li pa yon vèsyon Play Store siyen pou piblikasyon.
- Pa pataje fichye `google-services.json`, sekrè, modpas, oswa kle prive piblikman.
- Aplikasyon an konekte ak pwojè Firebase ki deja nan ZIP la. Workflow la pa kreye ni konfigire pwojè Firebase la. Si Firebase retounen erè pwojè/database oswa règleman, fòk nou korije sa anvan tout fonksyon sou entènèt mache.
- Kòd la bay wòl ADMIN otomatik sèlman si kont Google ki konekte a se adrès administratè ki deja fikse nan kòd la epi imel la verifye. Pa mete modpas nan GitHub.
