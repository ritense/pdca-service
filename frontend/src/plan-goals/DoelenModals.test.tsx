import React from 'react';
import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { FormulierModal, formulierNietGeopend } from './DoelenModals';

const formulier = { url: 'http://localhost:7505/instrument-aanvraag/?initial_data_reference=abc', productTitel: 'Financiele Intake' };

describe('FormulierModal', () => {
  it('shows the link to copy and why GZAC did not open it', () => {
    render(<FormulierModal link={{ formulier, reden: 'not_allowed' }} onClose={() => undefined} />);

    expect(screen.getByText('Formulier voor Financiele Intake')).toBeTruthy();
    expect(screen.getByLabelText('Link naar het formulier')).toHaveProperty('value', formulier.url);
    expect(screen.getByText(/GZAC staat deze link niet toe/)).toBeTruthy();
    expect(screen.getByText(/Kopieer de link en open hem zelf in een nieuw tabblad/)).toBeTruthy();
  });

  it('stays closed without a link', () => {
    render(<FormulierModal link={null} onClose={() => undefined} />);

    // Carbon keeps a closed modal in the DOM; `is-visible` is what shows it.
    expect(document.querySelector('.cds--modal')?.classList.contains('is-visible')).toBe(false);
  });

  it('is shown with a link', () => {
    render(<FormulierModal link={{ formulier, reden: 'blocked' }} onClose={() => undefined} />);

    expect(document.querySelector('.cds--modal')?.classList.contains('is-visible')).toBe(true);
    expect(screen.getByText(/Je browser liet geen nieuw tabblad toe/)).toBeTruthy();
  });
});

describe('formulierNietGeopend', () => {
  it('names the administrator for a link GZAC does not allow and the browser for a blocked tab', () => {
    expect(formulierNietGeopend('not_allowed')).toContain('beheerder');
    expect(formulierNietGeopend('blocked')).toContain('browser');
    expect(formulierNietGeopend('no_activation')).toContain('te lang');
    expect(formulierNietGeopend('unsupported')).toContain('GZAC');
  });
});
