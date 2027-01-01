function AndroidIcon() {
  return (
    <svg
      className="promo-marquee-icon"
      viewBox="0 0 24 24"
      fill="currentColor"
      aria-hidden="true"
      focusable="false"
    >
      <path d="M17.523 15.3414c-.5511 0-.9993-.4486-.9993-.9997s.4483-.9993.9993-.9993c.5511 0 .9993.4483.9993.9993.0001.5511-.4482.9997-.9993.9997m-11.046 0c-.5511 0-.9993-.4486-.9993-.9997s.4482-.9993.9993-.9993c.5511 0 .9993.4483.9993.9993 0 .5511-.4483.9997-.9993.9997m11.4045-6.02l1.9973-3.4592a.416.416 0 00-.1521-.5676.416.416 0 00-.5676.1521l-2.0223 3.503C15.5902 8.2439 13.8533 7.8508 12 7.8508s-3.5902.3931-5.1367 1.0989L4.841 5.4467a.4161.4161 0 00-.5677-.1521.4157.4157 0 00-.1521.5676l1.9973 3.4592C2.6889 11.1867.3432 14.6589 0 18.761h24c-.3435-4.1021-2.6892-7.5743-6.1185-9.4396" />
    </svg>
  );
}

const PHRASES = [
  <>
    ANSImuz will be renamed as <em>ANSImuzic</em>
  </>,
  <AndroidIcon />,
  <>A new ANSImuz Android version is on the way</>,
  <AndroidIcon />,
];

const REPEAT = 3;

function MarqueeGroup({ hidden }: { hidden?: boolean }) {
  return (
    <div className="promo-marquee-group" aria-hidden={hidden || undefined}>
      {Array.from({ length: REPEAT }, (_, r) =>
        PHRASES.map((phrase, i) => (
          <span
            className={
              i % 2 === 1 ? 'promo-marquee-item promo-marquee-item-icon' : 'promo-marquee-item'
            }
            key={`${r}-${i}`}
          >
            {phrase}
          </span>
        ))
      )}
    </div>
  );
}

export default function AnnouncementBar() {
  return (
    <aside
      className="promo-marquee"
      role="region"
      aria-label="Announcement: ANSImuz will be renamed as ANSImuzic. A new ANSImuz Android version is on the way."
    >
      <div className="promo-marquee-track" aria-hidden="true">
        <MarqueeGroup />
        <MarqueeGroup hidden />
      </div>
    </aside>
  );
}
