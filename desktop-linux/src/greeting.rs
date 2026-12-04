use chrono::{Local, Timelike};
use rand::Rng;

use crate::i18n::is_english;

pub const BILINGUAL_DAWN_QUOTE: &str = "Stay hungry, stay foolish";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum GreetingTimeSlot {
    Dawn,
    Morning,
    Afternoon,
    Evening,
    Night,
    LateNight,
}

impl GreetingTimeSlot {
    /// Maps local 24-hour clock `hour` (0..=23) to its poetic time bucket:
    /// - 05:00–08:59 -> `Dawn` (清晨)
    /// - 09:00–11:59 -> `Morning` (上午)
    /// - 12:00–16:59 -> `Afternoon` (午后)
    /// - 17:00–19:59 -> `Evening` (傍晚)
    /// - 20:00–23:59 -> `Night` (夜晚)
    /// - 00:00–04:59 -> `LateNight` (深夜)
    pub fn from_hour(hour: u32) -> Self {
        match hour % 24 {
            5..=8 => Self::Dawn,
            9..=11 => Self::Morning,
            12..=16 => Self::Afternoon,
            17..=19 => Self::Evening,
            20..=23 => Self::Night,
            _ => Self::LateNight,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EmptyChatGreeting {
    pub slot: GreetingTimeSlot,
    pub text: &'static str,
    pub is_english_ui: bool,
}

impl EmptyChatGreeting {
    /// True when the quote text itself is English/Latin (including the bilingual
    /// "Stay hungry, stay foolish" shown in both Chinese and English interfaces).
    pub fn is_latin_text(&self) -> bool {
        let mut has_ascii = false;
        for ch in self.text.chars() {
            let code = ch as u32;
            if (0x4E00..=0x9FFF).contains(&code) || (0x3400..=0x4DBF).contains(&code) {
                return false;
            }
            if ch.is_ascii_alphabetic() {
                has_ascii = true;
            }
        }
        has_ascii
    }
}

const ZH_DAWN: &[&str] = &[
    "竹露滴清响",
    "且将新火试新茶",
    "虚室生白",
    "一念既起，万象森罗",
    BILINGUAL_DAWN_QUOTE,
];

const ZH_MORNING: &[&str] = &[
    "云在青天水在瓶",
    "清风徐来，水波不兴",
    "既见君子，云胡不喜",
    "用心若镜，应而不藏",
    "直指人心",
    "无为而无不为",
];

const ZH_AFTERNOON: &[&str] = &[
    "万物静观皆自得",
    "行到水穷处，坐看云起时",
    "松花酿酒，春水煎茶",
    "乘物以游心",
    "应无所住，而生其心",
];

const ZH_EVENING: &[&str] = &[
    "山气日夕佳",
    "暮从碧山下，山月随人归",
    "山高月小，水落石出",
    "明心见性",
    "大音希声，大象无形",
];

const ZH_NIGHT: &[&str] = &[
    "明月松间照",
    "晚来天欲雪，能饮一杯无",
    "如是我闻",
    "月穿潭底水无痕",
];

const ZH_LATE_NIGHT: &[&str] = &[
    "万籁此都寂",
    "人闲桂花落，夜静春山空",
    "满船清梦压星河",
    "致虚极，守静笃",
];

const EN_DAWN: &[&str] = &[
    "What’s past is prologue",
    BILINGUAL_DAWN_QUOTE,
];

const EN_MORNING: &[&str] = &[
    "I dwell in Possibility",
    "Make it new",
    "I contain multitudes",
];

const EN_AFTERNOON: &[&str] = &[
    "To see a World in a Grain of Sand",
    "At the still point of the turning world",
];

const EN_EVENING: &[&str] = &["For peace comes dropping slow"];

const EN_NIGHT: &[&str] = &[
    "The silence that is in the starry sky",
    "The woods are lovely, dark and deep",
];

const EN_LATE_NIGHT: &[&str] = &[
    "And miles to go before I sleep",
    "We are such stuff as dreams are made on",
];

pub fn quotes_for(slot: GreetingTimeSlot, english: bool) -> &'static [&'static str] {
    match (slot, english) {
        (GreetingTimeSlot::Dawn, false) => ZH_DAWN,
        (GreetingTimeSlot::Morning, false) => ZH_MORNING,
        (GreetingTimeSlot::Afternoon, false) => ZH_AFTERNOON,
        (GreetingTimeSlot::Evening, false) => ZH_EVENING,
        (GreetingTimeSlot::Night, false) => ZH_NIGHT,
        (GreetingTimeSlot::LateNight, false) => ZH_LATE_NIGHT,
        (GreetingTimeSlot::Dawn, true) => EN_DAWN,
        (GreetingTimeSlot::Morning, true) => EN_MORNING,
        (GreetingTimeSlot::Afternoon, true) => EN_AFTERNOON,
        (GreetingTimeSlot::Evening, true) => EN_EVENING,
        (GreetingTimeSlot::Night, true) => EN_NIGHT,
        (GreetingTimeSlot::LateNight, true) => EN_LATE_NIGHT,
    }
}

pub fn pick_for_hour_with<F>(
    hour: u32,
    english: bool,
    excluding: Option<&str>,
    mut random_index: F,
) -> EmptyChatGreeting
where
    F: FnMut(usize) -> usize,
{
    let slot = GreetingTimeSlot::from_hour(hour);
    let pool = quotes_for(slot, english);
    let candidates: Vec<&'static str> = match excluding {
        Some(prev) if pool.len() > 1 => {
            let filtered: Vec<&'static str> = pool.iter().copied().filter(|&q| q != prev).collect();
            if filtered.is_empty() {
                pool.to_vec()
            } else {
                filtered
            }
        }
        _ => pool.to_vec(),
    };
    let idx = if candidates.len() <= 1 {
        0
    } else {
        random_index(candidates.len()).min(candidates.len() - 1)
    };
    EmptyChatGreeting {
        slot,
        text: candidates[idx],
        is_english_ui: english,
    }
}

pub fn current_local_slot() -> GreetingTimeSlot {
    GreetingTimeSlot::from_hour(Local::now().hour())
}

pub fn pick_for_now(excluding: Option<&str>) -> EmptyChatGreeting {
    let mut rng = rand::thread_rng();
    pick_for_hour_with(Local::now().hour(), is_english(), excluding, |bound| {
        rng.gen_range(0..bound)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn maps_all_24_hours_to_expected_time_slots() {
        for h in 0..=4 {
            assert_eq!(GreetingTimeSlot::from_hour(h), GreetingTimeSlot::LateNight);
        }
        for h in 5..=8 {
            assert_eq!(GreetingTimeSlot::from_hour(h), GreetingTimeSlot::Dawn);
        }
        for h in 9..=11 {
            assert_eq!(GreetingTimeSlot::from_hour(h), GreetingTimeSlot::Morning);
        }
        for h in 12..=16 {
            assert_eq!(GreetingTimeSlot::from_hour(h), GreetingTimeSlot::Afternoon);
        }
        for h in 17..=19 {
            assert_eq!(GreetingTimeSlot::from_hour(h), GreetingTimeSlot::Evening);
        }
        for h in 20..=23 {
            assert_eq!(GreetingTimeSlot::from_hour(h), GreetingTimeSlot::Night);
        }
    }

    #[test]
    fn bilingual_quote_appears_in_both_zh_and_en_dawn_pools() {
        let zh_dawn = quotes_for(GreetingTimeSlot::Dawn, false);
        let en_dawn = quotes_for(GreetingTimeSlot::Dawn, true);
        assert!(zh_dawn.contains(&BILINGUAL_DAWN_QUOTE));
        assert!(en_dawn.contains(&BILINGUAL_DAWN_QUOTE));
        assert_eq!(zh_dawn.len(), 5);
        assert_eq!(en_dawn.len(), 2);

        // No other Chinese slot contains English sentences
        for slot in [
            GreetingTimeSlot::Morning,
            GreetingTimeSlot::Afternoon,
            GreetingTimeSlot::Evening,
            GreetingTimeSlot::Night,
            GreetingTimeSlot::LateNight,
        ] {
            for &q in quotes_for(slot, false) {
                let g = EmptyChatGreeting {
                    slot,
                    text: q,
                    is_english_ui: false,
                };
                assert!(!g.is_latin_text(), "Unexpected Latin quote {q} in zh {slot:?}");
            }
            for &q in quotes_for(slot, true) {
                let g = EmptyChatGreeting {
                    slot,
                    text: q,
                    is_english_ui: true,
                };
                assert!(g.is_latin_text(), "Expected Latin quote {q} in en {slot:?}");
            }
        }
    }

    #[test]
    fn avoids_repeating_previous_quote_when_multiple_exist_and_handles_singleton() {
        let first = pick_for_hour_with(6, true, None, |_| 0);
        assert_eq!(first.text, "What’s past is prologue");
        let second = pick_for_hour_with(6, true, Some(first.text), |_| 0);
        assert_eq!(second.text, BILINGUAL_DAWN_QUOTE);
        assert!(second.is_latin_text());

        // Singleton pool (English Evening) still works cleanly when excluding itself
        let eve = pick_for_hour_with(18, true, Some("For peace comes dropping slow"), |_| 0);
        assert_eq!(eve.slot, GreetingTimeSlot::Evening);
        assert_eq!(eve.text, "For peace comes dropping slow");
    }
}
