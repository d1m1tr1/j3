package j3.ui.chat

/** The emoji of the shortcode [code] (`rocket` for `:rocket:`), as GitHub names them; null for a code it has none for. */
fun emojiFor(code: String): String? = EMOJI[code]

/** How many shortcodes j3 knows. */
val EMOJI_COUNT: Int get() = EMOJI.size

/**
 * The shortcodes that agents and people write most, by GitHub's names. Not all of GitHub's: a code that is not here
 * is shown as it was written, as GitHub shows a code it does not know.
 */
private val EMOJI: Map<String, String> = """
  rocket 🚀|tada 🎉|sparkles ✨|fire 🔥|bug 🐛|memo 📝|pencil 📝|pencil2 ✏️|white_check_mark ✅|heavy_check_mark ✔️|check ✔️
  x ❌|warning ⚠️|no_entry ⛔|no_entry_sign 🚫|construction 🚧|rotating_light 🚨|bulb 💡|zap ⚡|boom 💥|art 🎨
  recycle ♻️|wrench 🔧|hammer 🔨|hammer_and_wrench 🛠️|gear ⚙️|lock 🔒|unlock 🔓|key 🔑|closed_lock_with_key 🔐|package 📦
  truck 🚚|card_file_box 🗃️|file_folder 📁|open_file_folder 📂|page_facing_up 📄|bookmark_tabs 📑|books 📚|book 📖|green_book 📗|clipboard 📋
  pushpin 📌|round_pushpin 📍|paperclip 📎|link 🔗|mag 🔍|mag_right 🔎|chart_with_upwards_trend 📈|chart_with_downwards_trend 📉|bar_chart 📊|calendar 📅
  date 📅|hourglass ⌛|hourglass_flowing_sand ⏳|stopwatch ⏱️|alarm_clock ⏰|timer_clock ⏲️|bell 🔔|no_bell 🔕|loudspeaker 📢|mega 📣
  speech_balloon 💬|thought_balloon 💭|email 📧|envelope ✉️|inbox_tray 📥|outbox_tray 📤|globe_with_meridians 🌐|earth_africa 🌍|earth_americas 🌎|earth_asia 🌏
  computer 💻|desktop_computer 🖥️|keyboard ⌨️|iphone 📱|floppy_disk 💾|cd 💿|dvd 📀|electric_plug 🔌|battery 🔋|satellite 📡
  robot 🤖|alien 👽|ghost 👻|skull 💀|poop 💩|hankey 💩|thumbsup 👍|+1 👍|thumbsdown 👎|-1 👎
  ok_hand 👌|clap 👏|wave 👋|raised_hands 🙌|pray 🙏|muscle 💪|point_right 👉|point_left 👈|point_up 👆|point_down 👇
  eyes 👀|eye 👁️|brain 🧠|handshake 🤝|crossed_fingers 🤞|v ✌️|fist 👊|facepunch 👊|writing_hand ✍️|raised_hand ✋
  smile 😄|smiley 😃|grinning 😀|grin 😁|laughing 😆|joy 😂|rofl 🤣|wink 😉|blush 😊|innocent 😇
  slightly_smiling_face 🙂|upside_down_face 🙃|heart_eyes 😍|kissing_heart 😘|yum 😋|stuck_out_tongue 😛|sunglasses 😎|nerd_face 🤓|thinking 🤔|neutral_face 😐
  expressionless 😑|no_mouth 😶|smirk 😏|unamused 😒|roll_eyes 🙄|grimacing 😬|relieved 😌|pensive 😔|sleepy 😪|sleeping 😴
  mask 😷|dizzy_face 😵|exploding_head 🤯|cowboy_hat_face 🤠|partying_face 🥳|confused 😕|worried 😟|frowning_face ☹️|open_mouth 😮|astonished 😲
  flushed 😳|pleading_face 🥺|cry 😢|sob 😭|scream 😱|confounded 😖|disappointed 😞|sweat 😓|weary 😩|tired_face 😫
  angry 😠|rage 😡|triumph 😤|sweat_smile 😅|hugs 🤗|shushing_face 🤫|zipper_mouth_face 🤐|money_mouth_face 🤑|clown_face 🤡|imp 👿
  heart ❤️|orange_heart 🧡|yellow_heart 💛|green_heart 💚|blue_heart 💙|purple_heart 💜|black_heart 🖤|white_heart 🤍|broken_heart 💔|sparkling_heart 💖
  star ⭐|star2 🌟|dizzy 💫|sunny ☀️|cloud ☁️|umbrella ☔|snowflake ❄️|rainbow 🌈|ocean 🌊|droplet 💧
  seedling 🌱|evergreen_tree 🌲|deciduous_tree 🌳|herb 🌿|four_leaf_clover 🍀|fallen_leaf 🍂|cactus 🌵|rose 🌹|sunflower 🌻|cherry_blossom 🌸
  apple 🍎|green_apple 🍏|lemon 🍋|banana 🍌|watermelon 🍉|grapes 🍇|strawberry 🍓|peach 🍑|cherries 🍒|pizza 🍕
  hamburger 🍔|fries 🍟|coffee ☕|tea 🍵|beer 🍺|beers 🍻|wine_glass 🍷|cake 🍰|birthday 🎂|cookie 🍪
  dog 🐶|cat 🐱|mouse 🐭|rabbit 🐰|fox_face 🦊|bear 🐻|panda_face 🐼|koala 🐨|tiger 🐯|lion 🦁
  cow 🐮|pig 🐷|frog 🐸|monkey 🐵|see_no_evil 🙈|hear_no_evil 🙉|speak_no_evil 🙊|chicken 🐔|penguin 🐧|bird 🐦
  snake 🐍|turtle 🐢|whale 🐳|dolphin 🐬|fish 🐟|octopus 🐙|crab 🦀|butterfly 🦋|bee 🐝|honeybee 🐝
  unicorn 🦄|dragon 🐉|t-rex 🦖|sauropod 🦕|elephant 🐘|horse 🐴|racehorse 🐎|snail 🐌|ant 🐜|spider 🕷️
  car 🚗|taxi 🚕|bus 🚌|train 🚆|airplane ✈️|ship 🚢|bike 🚲|motorcycle 🏍️|helicopter 🚁|anchor ⚓
  house 🏠|office 🏢|hospital 🏥|bank 🏦|school 🏫|factory 🏭|tent ⛺|statue_of_liberty 🗽|moyai 🗿|world_map 🗺️
  trophy 🏆|medal_sports 🏅|1st_place_medal 🥇|2nd_place_medal 🥈|3rd_place_medal 🥉|soccer ⚽|basketball 🏀|football 🏈|tennis 🎾|dart 🎯
  video_game 🎮|game_die 🎲|jigsaw 🧩|chess_pawn ♟️|musical_note 🎵|notes 🎶|microphone 🎤|headphones 🎧|guitar 🎸|movie_camera 🎥
  camera 📷|camera_flash 📸|tv 📺|radio 📻|film_strip 🎞️|clapper 🎬|ticket 🎫|gift 🎁|balloon 🎈|confetti_ball 🎊
  money_with_wings 💸|moneybag 💰|dollar 💵|euro 💶|pound 💷|yen 💴|credit_card 💳|gem 💎|crown 👑|ring 💍
  hourglass_done ⌛|100 💯|1234 🔢|abc 🔤|abcd 🔡|capital_abcd 🔠|symbols 🔣|information_source ℹ️|question ❓|grey_question ❔
  exclamation ❗|heavy_exclamation_mark ❗|grey_exclamation ❕|bangbang ‼️|interrobang ⁉️|heavy_plus_sign ➕|heavy_minus_sign ➖|heavy_multiplication_x ✖️|heavy_division_sign ➗|infinity ♾️
  arrow_right ➡️|arrow_left ⬅️|arrow_up ⬆️|arrow_down ⬇️|arrow_upper_right ↗️|arrow_lower_right ↘️|arrow_forward ▶️|arrow_backward ◀️|arrows_counterclockwise 🔄|repeat 🔁
  leftwards_arrow_with_hook ↩️|arrow_right_hook ↪️|twisted_rightwards_arrows 🔀|fast_forward ⏩|rewind ⏪|pause_button ⏸️|stop_button ⏹️|record_button ⏺️|eject_button ⏏️|new 🆕
  free 🆓|up 🆙|cool 🆒|ok 🆗|sos 🆘|top 🔝|soon 🔜|back 🔙|end 🔚|on 🔛
  red_circle 🔴|orange_circle 🟠|yellow_circle 🟡|green_circle 🟢|large_blue_circle 🔵|blue_circle 🔵|purple_circle 🟣|black_circle ⚫|white_circle ⚪|red_square 🟥
  green_square 🟩|yellow_square 🟨|blue_square 🟦|white_large_square ⬜|black_large_square ⬛|small_red_triangle 🔺|small_red_triangle_down 🔻|large_orange_diamond 🔶|large_blue_diamond 🔷|radio_button 🔘
  ballot_box_with_check ☑️|o ⭕|copyright ©️|registered ®️|tm ™️|lipstick 💄|tshirt 👕|jeans 👖|necktie 👔|shirt 👕
  label 🏷️|bookmark 🔖|scroll 📜|newspaper 📰|crystal_ball 🔮|magic_wand 🪄|test_tube 🧪|microscope 🔬|telescope 🔭|dna 🧬
  pill 💊|syringe 💉|thermometer 🌡️|ambulance 🚑|stethoscope 🩺|adhesive_bandage 🩹|bricks 🧱|chains ⛓️|magnet 🧲|toolbox 🧰
  shield 🛡️|dagger 🗡️|crossed_swords ⚔️|bow_and_arrow 🏹|bomb 💣|firecracker 🧨|lock_with_ink_pen 🔏|scissors ✂️|straight_ruler 📏|triangular_ruler 📐
  heavy_dollar_sign 💲|chart 💹|ledger 📒|notebook 📓|notebook_with_decorative_cover 📔|closed_book 📕|blue_book 📘|orange_book 📙|card_index 🗂️|spiral_notepad 🗒️
  wastebasket 🗑️|file_cabinet 🗄️|mailbox 📫|postbox 📮|package_ 📦|basket 🧺|broom 🧹|soap 🧼|sponge 🧽|bathtub 🛁
  zzz 💤|sweat_drops 💦|dash 💨|anger 💢|speaking_head 🗣️|bust_in_silhouette 👤|busts_in_silhouette 👥|man 👨|woman 👩|baby 👶
  technologist 🧑‍💻|man_technologist 👨‍💻|woman_technologist 👩‍💻|ninja 🥷|superhero 🦸|mage 🧙|detective 🕵️|construction_worker 👷|guardsman 💂|cop 👮
  wheelchair ♿|recycle_sign ♻️|beginner 🔰|trident 🔱|fleur_de_lis ⚜️|atom_symbol ⚛️|yin_yang ☯️|peace_symbol ☮️|radioactive ☢️|biohazard ☣️
  moon 🌙|crescent_moon 🌙|full_moon 🌕|new_moon 🌑|sun_with_face 🌞|comet ☄️|milky_way 🌌|volcano 🌋|mountain ⛰️|desert 🏜️
""".trim().split('\n', '|').map { it.trim() }.filter { it.isNotEmpty() }.associate { pair ->
  pair.substringBefore(' ') to pair.substringAfter(' ')
}.filterKeys { !it.endsWith("_") }
