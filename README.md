# WatchToQin-BT

דו-כיווני: העברת **תמונות וקבצי אודיו** בבלוטות' ישיר (Classic RFCOMM) בין **Samsung Galaxy Watch 7 (Wear OS 5 / API 34)** לבין **Xiaomi QIN S1 (Android 4.4.4 / API 19)** — ללא אינטרנט, ללא טלפון מתווך, ועם המשך אוטומטי (Resume) ואימות CRC32.

## מבנה הפרויקט
- **`:protocol`** — פרוטוקול בינארי ומנוע העברה דו-כיווני (Java 8 טהור, נבדק ב-JVM עם `SessionTest`).
- **`:btcore`** — ספריית Android משותפת (`minSdk 19`, ללא AndroidX): שרת/לקוח RFCOMM עם נפילות חכמות (Insecure → Secure → SDP refresh), סורק מדיה (`MediaSource`), שמירה ב-MediaStore (שעון) או תיקיות ציבוריות + `MediaScanner` (QIN), ואבחון תקלות (`Diagnostics`).
- **`:watch`** — אפליקציית **Wear OS** ל-Galaxy Watch 7 (Kotlin + Jetpack Compose for Wear OS, עברית RTL, משוב רטט/Haptics על חיבור/סיום/שגיאה, ושירות רקע `connectedDevice`).
- **`:qin`** — אפליקציית **Android 4.4.4** ל-Xiaomi QIN S1 (Java + Framework Views, ניווט D-pad מלא + קיצורי מקשים `1–5`, עברית דרך `values-iw`, ושירות רקע `TransferService`).

## הורדת קבצי APK
ה-GitHub Actions Workflow (`.github/workflows/android-build.yml`) בונה בכל Push שני קבצי APK נפרדים:
1. **`W2Q-QIN-Android4.4-debug`** — להתקנה על ה-Xiaomi QIN S1.
2. **`W2Q-Watch-WearOS-debug`** — להתקנה על ה-Galaxy Watch 7 (דרך Wireless Debugging / ADB).

## שימוש ראשון
1. פתח **העברת W2Q** ב-QIN — הסטטוס יהפוך ל-`"ממתין לשעון…"`.
2. בחיבור הראשון בלבד, לחץ ב-QIN על **`1 · הפוך לגלוי (5 דק')`**.
3. פתח **העברת W2Q** בשעון, אשר הרשאות, ולחץ **`חפש QIN`** ובחר את ה-QIN מהרשימה.
4. לאחר החיבור (רטט קצר בשעון), ניתן לשלוח תמונות ואודיו **בשני הכיוונים** במקביל.
5. קבצים שהתקבלו נשמרים ב-`Pictures/WatchToQin`, `Music/WatchToQin` או `Download/WatchToQin`.

לניתוח מלא של כל תקלה אפשרית ופתרונה ראו **[`TROUBLESHOOTING.md`](TROUBLESHOOTING.md)**.
