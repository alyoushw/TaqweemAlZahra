مزامنة التلاوات مع النص (توقيت كل عبارة من الصوت نفسه).
يلزم: python venv فيه torch وtorchaudio وuroman وffmpeg. الخطوات لكل تسجيل:
1. `emis.py AUDIO emis/KEY.v2.npy 1` — يسمع الصوت (الأبطأ، تقريباً ٠٫٣× من مدة التسجيل على معالج واحد).
2. `align2.py emis/KEY.v2.npy prayers.json PRAYER_ID sync2/KEY.json` — يطابق النص كله على الصوت ويقصّر العبارات الطويلة.
3. `check.py emis/KEY.v2.npy prayers.json PRAYER_ID sync2/KEY.json` — فحص البداية والوسط والنهاية؛ يُنشر إذا الكل ≥٨٠٪ والمجموع ≥٩٠٪.
4. `pub1.py PRAYER_ID RECITER [--dropruns 4] [--name .. --url .. --mirror ..]` — يضيف التوقيت إلى release/recitations.json ويدفعه.
(KEY = RECITER_PRAYERID؛ نتائج الفحص تُسجَّل في sync2/results.tsv)
