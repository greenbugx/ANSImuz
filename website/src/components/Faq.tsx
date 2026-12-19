import { useState } from 'react';
import { FAQS } from '../content';
import SectionHeader from './SectionHeader';

export default function Faq() {
  const [openIndex, setOpenIndex] = useState<number | null>(null);

  return (
    <section className="section" id="faq">
      <div className="container">
        <SectionHeader
          index="04"
          label="FAQ"
          title="Questions, answered."
          intro="The things people ask before they install. If something is missing, open an issue on GitHub."
        />

        <div className="faq-list">
          {FAQS.map((faq, index) => {
            const isOpen = openIndex === index;
            const triggerId = `faq-trigger-${index}`;
            const panelId = `faq-panel-${index}`;

            return (
              <div
                className={`faq-item${isOpen ? ' is-open' : ''}`}
                key={faq.question}
              >
                <button
                  type="button"
                  className="faq-trigger"
                  id={triggerId}
                  aria-expanded={isOpen}
                  aria-controls={panelId}
                  onClick={() => setOpenIndex((prev) => (prev === index ? null : index))}
                >
                  <span className="faq-index">{String(index + 1).padStart(2, '0')}</span>
                  <span className="faq-question">{faq.question}</span>
                  <span className="faq-marker" aria-hidden="true">
                    +
                  </span>
                </button>
                <div
                  className="faq-panel"
                  id={panelId}
                  role="region"
                  aria-labelledby={triggerId}
                  aria-hidden={!isOpen}
                  inert={!isOpen}
                >
                  <div className="faq-panel-inner">
                    <div className="faq-answer">
                      <p>{faq.answer}</p>
                    </div>
                  </div>
                </div>
              </div>
            );
          })}
        </div>
      </div>
    </section>
  );
}
