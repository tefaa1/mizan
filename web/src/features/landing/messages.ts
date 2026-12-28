import { defineMessages } from '@/i18n/define'

/** English copy of the public landing page; keys are used as t('landing.<key>'). */
export const messages = defineMessages('landing', {
  documentTitle: 'Finance back office for cash-on-delivery commerce',
  'nav.label': 'Landing page',
  'nav.how': 'How it works',
  'nav.honest': 'What is simulated',
  'nav.signIn': 'Personas',
  'hero.eyebrow': 'Finance back office for cash-on-delivery commerce',
  'hero.title': 'Mizan',
  'hero.tagline': 'Cash on delivery, accounted for.',
  'hero.lead':
    'Couriers collect your cash at the door and pay it back weeks later, net of fees, in statements nobody formats the same way. Mizan reads those statements, proves every remittance against the bank, chases what went missing and keeps books that tie out.',
  'hero.cta': 'Open the demo',
  'hero.ctaHint': 'No sign-up. Pick a persona and you are in a private sandbox.',
  'hero.secondary': 'See how it works',
  'honest.label': 'Honest labels',
  'honest.simulated': 'Simulated data',
  'honest.fictional': 'Fictional companies and people',
  'honest.mock': 'Mock couriers, payment providers and banks',
  'honest.noMoney': 'No real money moves',
  'figure.title': 'Where Swift Courier’s November cash went',
  'figure.caption': 'Sahra Botanicals (fictional), cash collected on delivery in November 2026, simulated.',
  'figure.collected': 'Collected',
  'figure.fees': 'Courier fees',
  'figure.remitted': 'Remitted',
  'figure.banked': 'Banked',
  'figure.unexplained': 'Unexplained',
  'problems.title': 'The four places COD money gets lost',
  'problems.statements.title': 'Courier statements',
  'problems.statements.body':
    'Every courier sends a different spreadsheet: merged headers, Arabic column names, totals that do not foot. Mizan maps each layout once, checks the arithmetic and keeps the original file as evidence.',
  'problems.bank.title': 'Bank proof',
  'problems.bank.body':
    'One deposit pays for three remittances, minus a charge nobody mentioned. Mizan proposes the match, a second person approves it, and the connection stays visible line by line.',
  'problems.leaks.title': 'Leaked cash',
  'problems.leaks.body':
    'Short remittances, fees above contract, parcels marked delivered but never paid. Each becomes an exception with an owner, a due date and, when it is worth it, a claim with an evidence pack.',
  'problems.books.title': 'Books that tie out',
  'problems.books.body':
    'Every step posts to a double-entry ledger by rules you can read. The trial balance ties out, and an auditor can follow any number back to the file it came from.',
  'story.title': 'The demo in sixty seconds',
  'story.intro': 'Sahra Botanicals, a fictional skincare brand in Cairo, closes November. Follow one courier statement through the back office.',
  'story.1': 'Import Swift Courier’s November statement and map its columns once.',
  'story.2': 'Mizan checks the footing and matches 1,412 orders to their deliveries.',
  'story.3': 'The remittance meets its bank line at Pyramid Commercial Bank. One deposit, three statements, one fee.',
  'story.4': 'EGP 23,280 is unexplained: an exception opens, then a claim with an evidence pack.',
  'story.5': 'Journals post by rule; the trial balance ties out; the cockpit shows cash in transit by courier.',
  'who.title': 'Who it is for',
  'who.body':
    'Online merchants in Egypt and the Gulf who sell cash on delivery through couriers and payment providers, their finance teams and the auditors who sign off on them.',
  'what.title': 'What it is',
  'what.body':
    'A working finance back office: statement intake, settlement, bank reconciliation, disputes and a double-entry ledger, behind real roles and permissions. Built as a portfolio project.',
  'footer.note':
    'Mizan is a portfolio project. Sahra Botanicals, its couriers, its payment providers and its banks are fictional. All data is simulated and resets on demand.',
})
