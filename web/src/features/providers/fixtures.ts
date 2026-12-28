/** Swift Courier contract version 1 as the seed ships it (backend/src/main/resources/seed/contracts/SWIFT.json). Test-only. */
import type { ContractTerms } from './api'

export const SWIFT_TERMS: ContractTerms = {
  currency: 'EGP',
  zones: {
    CAIRO: [
      'Cairo',
      'Giza'
    ],
    ALEX: [
      'Alexandria'
    ],
    DELTA: [
      'Dakahlia',
      'Gharbia',
      'Sharqia',
      'Qalyubia',
      'Monufia',
      'Beheira'
    ],
    CANAL: [
      'Port Said',
      'Ismailia',
      'Suez'
    ],
    UPPER: [
      'Minya',
      'Asyut',
      'Sohag',
      'Qena',
      'Luxor',
      'Aswan'
    ]
  },
  rateCard: [
    {
      zone: 'CAIRO',
      maxGrams: 1000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 4500
    },
    {
      zone: 'CAIRO',
      maxGrams: 2000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 5500
    },
    {
      zone: 'CAIRO',
      maxGrams: 3000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 6500
    },
    {
      zone: 'ALEX',
      maxGrams: 1000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 5500
    },
    {
      zone: 'ALEX',
      maxGrams: 2000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 6500
    },
    {
      zone: 'ALEX',
      maxGrams: 3000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 7500
    },
    {
      zone: 'DELTA',
      maxGrams: 1000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 5500
    },
    {
      zone: 'DELTA',
      maxGrams: 2000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 6500
    },
    {
      zone: 'DELTA',
      maxGrams: 3000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 7500
    },
    {
      zone: 'CANAL',
      maxGrams: 1000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 6000
    },
    {
      zone: 'CANAL',
      maxGrams: 2000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 7000
    },
    {
      zone: 'CANAL',
      maxGrams: 3000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 8000
    },
    {
      zone: 'UPPER',
      maxGrams: 1000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 7000
    },
    {
      zone: 'UPPER',
      maxGrams: 2000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 8000
    },
    {
      zone: 'UPPER',
      maxGrams: 3000,
      service: 'STANDARD',
      feeType: 'DELIVERY',
      amountMinor: 9000
    }
  ],
  extraKgMinor: 1000,
  codFee: {
    rateBp: 100,
    minMinor: 500,
    maxMinor: 5000
  },
  returnFeeMinor: 2500,
  refusalFee: {
    merchantMinor: 2500,
    customerMinor: 0
  },
  vatRateBp: 1400,
  rounding: {
    mode: 'HALF_UP',
    level: 'LINE'
  },
  tolerance: {
    minor: 100,
    bp: 0
  },
  payout: {
    cadence: 'MONTHLY',
    minimumMinor: 0
  },
  lag: {
    expectedBd: 25,
    graceBd: 3
  },
  claimWindowsBd: {
    DELIVERED_NOT_REMITTED: 60,
    SHORT_COLLECTION: 20,
    FEE_OVERCHARGE: 20,
    DUPLICATE_CHARGE: 30,
    STATUS_CONFLICT: 20,
    WEIGHT_BAND_DISPUTE: 20,
    SHORT_REMITTANCE: 20,
    LOST_PARCEL: 30,
    STATEMENT_DOES_NOT_FOOT: 20
  },
  liability: {
    DEFAULT: {
      rule: 'FULL_EXPOSURE'
    },
    DELIVERED_NOT_REMITTED: {
      rule: 'DECLARED_VALUE_CAPPED',
      capMinor: 200000
    },
    LOST_PARCEL: {
      rule: 'DECLARED_VALUE_CAPPED',
      capMinor: 300000
    }
  },
  responseTimeBd: 10
}
