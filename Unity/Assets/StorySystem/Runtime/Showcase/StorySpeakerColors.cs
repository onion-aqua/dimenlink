using UnityEngine;

namespace Campus.Story
{
    static class StorySpeakerColors
    {
        public static Color Get(string characterId, string speakerName)
        {
            int color = Find(characterId) ?? Find(speakerName?.Trim()) ?? 0xB8C2CE;
            return new Color32((byte)(color >> 16), (byte)((color >> 8) & 0xFF), (byte)(color & 0xFF), 255);
        }

        // The idol profile and dialogue accents use the same palette in the official share.css.
        // https://gakuen.idolmaster-official.jp/assets/css/share.css
        static int? Find(string speaker) => speaker switch
        {
            "hski" or "咲季" or "花海咲季" => 0xE30F25,
            "ttmr" or "手毬" or "月村手毬" => 0x0C7BBB,
            "fktn" or "ことね" or "琴音" or "藤田ことね" or "藤田琴音" => 0xF8C112,
            "amao" or "麻央" or "有村麻央" => 0x7F1184,
            "kllj" or "リーリヤ" or "葛城リーリヤ" or "葛城莉莉亚" or "葛城莉莉亞" => 0xEAFDFF,
            "kcna" or "千奈" or "倉本千奈" or "仓本千奈" => 0xF68B1F,
            "ssmk" or "清夏" or "紫雲清夏" or "紫云清夏" => 0x7CFC00,
            "shro" or "広" or "篠澤広" or "篠泽广" => 0x00AFCC,
            "hrnm" or "莉波" or "姫崎莉波" or "姬崎莉波" => 0xF6ADC6,
            "hume" or "佑芽" or "花海佑芽" => 0xEA533A,
            "hmsz" or "美鈴" or "美铃" or "秦谷美鈴" or "秦谷美铃" => 0x7A99CF,
            "jsna" or "星南" or "十王星南" => 0xF6AE54,
            "atbm" or "燕" or "雨夜燕" => 0x7B68EE,
            "hkne" or "香名江" or "氷渡香名江" or "冰渡香名江" => 0x008969,
            "nasr" or "あさり先生" or "根緒亜紗里" or "根绪亚纱里" => 0xF39800,
            // The dance trainer and Robin use accents sampled from their imported outfit textures.
            "trda" or "ダンストレーナー" or "舞蹈教练" or "舞蹈教練" => 0x384868,
            "robin-trial-0000" or "Robin" or "知更鸟" or "知更鳥" or "知更鸟 · Robin" => 0x6878C8,
            _ => null,
        };
    }
}
