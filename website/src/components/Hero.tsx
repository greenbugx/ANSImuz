import { useState } from 'react';
import { LINKS, VERSION } from '../content';

const SCREENSHOTS = [
  {
    id: 'back',
    className: 'deck-card-back',
    src: '/screenshots/3.webp',
    alt: 'ANSImuz playing Without Me - Eminem with lyrics and album cover',
    width: 1881,
    height: 933,
  },
  {
    id: 'middle',
    className: 'deck-card-middle',
    src: '/screenshots/2.webp',
    alt: 'ANSImuz command palette',
    width: 1882,
    height: 933,
  },
  {
    id: 'front',
    className: 'deck-card-front',
    src: '/screenshots/1.webp',
    alt: 'ANSImuz main screen',
    width: 1882,
    height: 936,
  },
];

function LinuxIcon() {
  return (
    <svg
      className="platform-logo platform-logo-linux"
      width="17"
      height="20"
      viewBox="0 0 256 295"
      aria-hidden="true"
    >
      <defs>
        <linearGradient id="logosLinuxTux0" x1="48.548%" x2="51.047%" y1="115.276%" y2="41.364%">
          <stop offset="0%" stopColor="#FFEED7" />
          <stop offset="100%" stopColor="#BDBFC2" />
        </linearGradient>
        <linearGradient id="logosLinuxTux1" x1="54.407%" x2="46.175%" y1="2.404%" y2="90.542%">
          <stop offset="0%" stopColor="#FFF" stopOpacity=".8" />
          <stop offset="100%" stopColor="#FFF" stopOpacity="0" />
        </linearGradient>
        <linearGradient id="logosLinuxTux2" x1="51.86%" x2="47.947%" y1="88.248%" y2="9.748%">
          <stop offset="0%" stopColor="#FFEED7" />
          <stop offset="100%" stopColor="#BDBFC2" />
        </linearGradient>
        <linearGradient id="logosLinuxTux3" x1="49.925%" x2="49.924%" y1="85.49%" y2="13.811%">
          <stop offset="0%" stopColor="#FFEED7" />
          <stop offset="100%" stopColor="#BDBFC2" />
        </linearGradient>
        <linearGradient id="logosLinuxTux4" x1="53.901%" x2="45.956%" y1="3.102%" y2="93.895%">
          <stop offset="0%" stopColor="#FFF" stopOpacity=".65" />
          <stop offset="100%" stopColor="#FFF" stopOpacity="0" />
        </linearGradient>
        <linearGradient id="logosLinuxTux5" x1="45.593%" x2="54.811%" y1="5.475%" y2="93.524%">
          <stop offset="0%" stopColor="#FFF" stopOpacity=".65" />
          <stop offset="100%" stopColor="#FFF" stopOpacity="0" />
        </linearGradient>
        <linearGradient id="logosLinuxTux6" x1="49.984%" x2="49.984%" y1="89.845%" y2="40.632%">
          <stop offset="0%" stopColor="#FFEED7" />
          <stop offset="100%" stopColor="#BDBFC2" />
        </linearGradient>
        <linearGradient id="logosLinuxTux7" x1="53.505%" x2="42.746%" y1="99.975%" y2="23.545%">
          <stop offset="0%" stopColor="#FFEED7" />
          <stop offset="100%" stopColor="#BDBFC2" />
        </linearGradient>
        <linearGradient id="logosLinuxTux8" x1="49.841%" x2="50.241%" y1="13.229%" y2="94.673%">
          <stop offset="0%" stopColor="#FFF" stopOpacity=".8" />
          <stop offset="100%" stopColor="#FFF" stopOpacity="0" />
        </linearGradient>
        <linearGradient id="logosLinuxTux9" x1="49.927%" x2="50.727%" y1="37.327%" y2="92.782%">
          <stop offset="0%" stopColor="#FFF" stopOpacity=".65" />
          <stop offset="100%" stopColor="#FFF" stopOpacity="0" />
        </linearGradient>
        <linearGradient id="logosLinuxTuxa" x1="49.876%" x2="49.876%" y1="2.299%" y2="81.204%">
          <stop offset="0%" stopColor="#FFF" stopOpacity=".65" />
          <stop offset="100%" stopColor="#FFF" stopOpacity="0" />
        </linearGradient>
        <linearGradient id="logosLinuxTuxb" x1="49.833%" x2="49.824%" y1="2.272%" y2="71.799%">
          <stop offset="0%" stopColor="#FFF" stopOpacity=".65" />
          <stop offset="100%" stopColor="#FFF" stopOpacity="0" />
        </linearGradient>
        <linearGradient id="logosLinuxTuxc" x1="53.467%" x2="38.949%" y1="48.921%" y2="98.1%">
          <stop offset="0%" stopColor="#FFA63F" />
          <stop offset="100%" stopColor="#FF0" />
        </linearGradient>
        <linearGradient id="logosLinuxTuxd" x1="52.373%" x2="47.579%" y1="143.009%" y2="-64.622%">
          <stop offset="0%" stopColor="#FFEED7" />
          <stop offset="100%" stopColor="#BDBFC2" />
        </linearGradient>
        <linearGradient id="logosLinuxTuxe" x1="30.581%" x2="65.887%" y1="34.024%" y2="89.175%">
          <stop offset="0%" stopColor="#FFA63F" />
          <stop offset="100%" stopColor="#FF0" />
        </linearGradient>
        <linearGradient id="logosLinuxTuxf" x1="59.572%" x2="48.361%" y1="-17.216%" y2="66.118%">
          <stop offset="0%" stopColor="#FFF" stopOpacity=".65" />
          <stop offset="100%" stopColor="#FFF" stopOpacity="0" />
        </linearGradient>
        <linearGradient id="logosLinuxTuxg" x1="47.769%" x2="51.373%" y1="1.565%" y2="104.313%">
          <stop offset="0%" stopColor="#FFF" stopOpacity=".65" />
          <stop offset="100%" stopColor="#FFF" stopOpacity="0" />
        </linearGradient>
        <linearGradient id="logosLinuxTuxh" x1="43.55%" x2="57.114%" y1="4.533%" y2="92.827%">
          <stop offset="0%" stopColor="#FFF" stopOpacity=".65" />
          <stop offset="100%" stopColor="#FFF" stopOpacity="0" />
        </linearGradient>
        <linearGradient id="logosLinuxTuxi" x1="49.733%" x2="50.558%" y1="17.609%" y2="99.385%">
          <stop offset="0%" stopColor="#FFA63F" />
          <stop offset="100%" stopColor="#FF0" />
        </linearGradient>
        <linearGradient id="logosLinuxTuxj" x1="50.17%" x2="49.68%" y1="2.89%" y2="94.17%">
          <stop offset="0%" stopColor="#FFF" stopOpacity=".65" />
          <stop offset="100%" stopColor="#FFF" stopOpacity="0" />
        </linearGradient>
        <filter id="logosLinuxTuxk" width="200%" height="200%" x="-50%" y="-50%" filterUnits="objectBoundingBox">
          <feOffset in="SourceAlpha" result="shadowOffsetOuter1" />
          <feGaussianBlur in="shadowOffsetOuter1" result="shadowBlurOuter1" stdDeviation="6.5" />
        </filter>
      </defs>
      <g fill="none">
        <path
          fill="#000"
          fillOpacity=".2"
          d="M235.125 249.359c0 17.355-52.617 31.497-117.54 31.497S.044 266.806.044 249.359c0-17.356 52.618-31.498 117.54-31.498c64.924 0 117.45 14.142 117.541 31.498"
          filter="url(#logosLinuxTuxk)"
          transform="translate(10)"
        />
        <path
          fill="#000"
          d="M63.213 215.474c-11.387-16.346-13.591-69.606 12.947-102.39C89.292 97.383 92.69 86.455 93.7 71.67c.734-16.805-11.846-66.851 35.537-70.616c48.027-3.857 45.364 43.526 45.088 68.596c-.183 21.12 15.52 33.15 26.355 49.68c19.927 30.303 18.274 82.461-3.765 110.745c-27.916 35.354-51.791 20.018-67.678 21.304c-29.752 1.745-30.762 17.54-66.024-35.905"
        />
        <path
          fill="url(#logosLinuxTux0)"
          d="M169.1 122.451c8.265 7.622 29.661 41.69-4.224 62.995c-11.937 7.438 10.653 35.721 21.488 22.039c19.193-24.61 6.98-63.913-4.591-77.963c-7.714-9.917-19.651-13.774-12.672-7.07"
          transform="translate(10)"
        />
        <path
          fill="#000"
          stroke="#000"
          strokeWidth=".977"
          d="M176.805 117.86c13.59 11.02 38.292 49.587 2.204 74.748c-11.846 7.806 10.468 32.508 23.049 19.927c43.618-43.894-1.102-94.308-16.53-111.664c-13.774-15.151-25.987 3.49-8.723 16.989z"
        />
        <path
          fill="url(#logosLinuxTux1)"
          d="M147.245 25.02c-.459 12.581-14.325 23.51-30.946 24.52c-16.621 1.01-29.66-8.54-29.202-21.121c.46-12.581 14.326-23.509 30.947-24.519c16.62-.918 29.66 8.54 29.201 21.12"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTux2)"
          d="M107.483 54.957c.46 8.173-3.397 15.06-8.723 15.335c-5.326.276-10.01-6.06-10.469-14.233c-.459-8.173 3.398-15.06 8.724-15.335c5.326-.276 10.01 6.06 10.468 14.233"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTux3)"
          d="M117.125 55.6c.184 9.458 6.337 16.988 13.683 16.805c7.346-.184 13.131-7.99 12.948-17.54c-.184-9.458-6.336-16.988-13.683-16.804c-7.346.183-13.223 8.08-12.948 17.539"
          transform="translate(10)"
        />
        <path
          fill="#000"
          d="M133.186 57.712c-.092 5.234 2.48 9.458 5.877 9.458c3.306 0 6.153-4.224 6.245-9.366c.091-5.234-2.48-9.459-5.878-9.459c-3.397 0-6.152 4.225-6.244 9.367m-21.212.092c.459 4.316-1.194 7.989-3.582 8.356c-2.387.276-4.683-2.938-5.142-7.254c-.46-4.316 1.194-7.99 3.581-8.357c2.388-.275 4.684 2.939 5.143 7.255"
        />
        <path
          fill="url(#logosLinuxTux4)"
          d="M124.564 54.773c-.276 2.939 1.102 5.326 3.03 5.51c1.928.184 3.765-2.112 4.04-4.959c.276-2.938-1.102-5.326-3.03-5.51c-1.928-.183-3.765 2.113-4.04 4.96"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTux5)"
          d="M99.953 55.508c.276 2.388-.734 4.5-2.203 4.683c-1.47.184-2.847-1.653-3.123-4.132c-.275-2.388.735-4.5 2.204-4.683c1.47-.184 2.847 1.744 3.122 4.132"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTux6)"
          d="M71.027 145.684c6.52-14.785 20.386-40.772 20.662-60.883c0-15.978 47.843-19.835 51.7-3.856c3.856 15.978 13.59 39.853 19.834 51.424c6.245 11.478 24.335 48.118 5.051 80.074c-17.356 28.284-69.973 50.69-98.073-3.856c-9.55-18.917-7.806-42.333.826-62.903"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTux7)"
          d="M65.15 134.664c-5.601 10.56-17.172 38.293 11.112 53.445c30.395 16.162 30.303 49.312-6.245 33.517c-33.425-14.233-18.641-71.902-9.274-85.676c6.06-9.642 15.243-21.488 4.407-1.286"
          transform="translate(10)"
        />
        <path
          fill="#000"
          stroke="#000"
          strokeWidth="1.25"
          d="M79.925 122.727c-8.907 14.509-30.211 48.669-1.652 66.484c38.384 23.6 27.548 47.108-7.53 25.895c-49.404-29.568-5.97-89.257 13.774-112.03c22.59-25.529 4.316 4.683-4.592 19.65z"
        />
        <path
          fill="url(#logosLinuxTux8)"
          d="M156.428 151.285c0 16.162-15.519 37.1-42.15 36.916c-27.456.183-39.118-20.754-39.118-36.916c0-16.161 18.182-29.293 40.588-29.293c22.498.092 40.68 13.132 40.68 29.293"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTux9)"
          d="M141.92 100.504c-.276 16.713-11.204 20.662-24.978 20.662c-13.775 0-23.784-2.48-24.978-20.662c0-11.387 11.203-17.998 24.978-17.998c13.774-.092 24.977 6.52 24.977 17.998"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTuxa)"
          d="M58.63 126.216c9-13.682 28.008-34.711 3.582 2.939c-19.835 31.038-7.346 50.965-.918 56.474c18.549 16.53 17.814 27.64 3.214 18.917c-31.314-18.641-24.794-50.047-5.878-78.33"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTuxb)"
          d="M188.936 131.818c-7.806-16.07-32.6-56.842 1.193-9.459c30.763 42.884 9.183 72.729 5.326 75.667c-3.856 2.939-16.804 8.908-13.04-1.469c3.858-10.377 22.958-30.028 6.52-64.74"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTuxc)"
          stroke="#E68C3F"
          strokeWidth="6.25"
          d="M51.835 258.542c-20.57-10.928-50.414 2.112-39.578-27.457c2.204-6.704-3.214-16.805.275-23.325c4.133-7.989 13.04-6.244 18.366-11.57c5.234-5.51 8.54-15.06 18.366-13.59c9.734 1.468 16.254 13.406 23.049 28.099c5.05 10.468 22.865 25.253 21.672 37.007c-1.47 17.998-21.948 21.396-42.15 10.836z"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTuxd)"
          d="M201.608 189.119c-3.122 5.877-16.162 15.335-24.886 12.856c-8.815-2.388-12.856-15.795-11.111-25.988c1.653-11.386 11.111-12.03 23.05-6.336c12.855 6.336 16.712 11.662 12.947 19.468"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTuxe)"
          stroke="#E68C3F"
          strokeWidth="6.251"
          d="M194.445 253.49c15.06-18.273 48.578-14.508 25.988-39.577c-4.775-5.418-3.306-16.989-9.183-21.947c-6.887-6.061-14.509-1.102-21.488-4.224c-6.979-3.398-14.325-9.918-22.865-5.327c-8.54 4.684-9.459 16.805-10.285 32.783c-.735 11.479-11.203 30.671-5.602 41.231c8.081 16.346 29.11 14.142 43.435-2.938z"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTuxf)"
          d="M187.925 229.064c23.325-34.435 5.97-34.16.092-36.823c-5.877-2.755-12.03-8.173-18.916-4.408c-6.888 3.857-7.255 13.775-7.439 26.814c-.275 9.367-8.08 25.07-3.397 33.793c5.693 10.193 19.467-4.591 29.66-19.376"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTuxg)"
          d="M47.06 234.023c-34.895-22.59-18.55-30.303-13.315-33.885c6.336-4.591 6.428-13.407 14.233-12.58c7.806.826 12.397 10.468 17.631 22.406c3.857 8.54 17.264 19.927 16.254 29.753c-1.285 11.57-19.743 3.948-34.803-5.694"
          transform="translate(10)"
        />
        <path
          fill="#000"
          d="M209.588 188.843c-2.755 4.776-13.958 12.306-21.396 10.285c-7.622-1.928-11.112-12.672-9.55-20.753c1.377-9.183 9.55-9.642 19.834-5.05c10.928 4.958 14.326 9.182 11.112 15.518"
        />
        <path
          fill="url(#logosLinuxTuxh)"
          d="M192.058 186.18c-1.745 3.306-9.091 8.54-14.234 7.163c-5.142-1.377-7.713-8.815-6.887-14.417c.735-6.336 6.244-6.704 13.223-3.581c7.53 3.49 9.918 6.428 7.898 10.835"
          transform="translate(10)"
        />
        <path
          fill="url(#logosLinuxTuxi)"
          stroke="#E68C3F"
          strokeWidth="3.75"
          d="M97.107 66.344c3.673-3.398 12.58-13.774 29.477-2.939c3.122 2.02 5.693 2.204 11.662 4.775c12.03 4.96 6.336 16.897-6.52 20.937c-5.51 1.745-10.468 8.449-20.386 7.806c-8.54-.46-10.744-6.06-15.978-9.091c-9.275-5.234-10.652-12.305-5.602-16.07c5.051-3.765 6.98-5.143 7.347-5.418z"
          transform="translate(10)"
        />
        <path
          stroke="#E68C3F"
          strokeWidth="2.5"
          d="M148.43 75.986c-5.05.275-15.979 11.203-27.457 11.203c-11.479 0-18.366-10.652-20.11-10.652"
        />
        <path
          fill="url(#logosLinuxTuxj)"
          d="M102.8 65.426c1.837-1.653 7.622-6.153 15.244-1.562c1.653.919 3.306 1.929 5.693 3.306c4.867 2.847 2.48 6.98-3.398 9.55c-2.663 1.102-7.07 3.49-10.376 3.306c-3.673-.367-6.153-2.755-8.54-4.316c-4.5-2.938-4.224-5.418-2.112-7.346c1.56-1.47 3.305-2.847 3.49-2.938"
          transform="translate(10)"
        />
      </g>
    </svg>
  );
}

function FedoraIcon() {
  return (
    <svg
      className="platform-logo platform-logo-fedora"
      width="17"
      height="17"
      viewBox="0 0 256 256"
      aria-hidden="true"
    >
      <path
        fill="#294172"
        d="M256 128.004C256 57.31 198.691 0 127.998 0C57.336 0 .05 57.262 0 127.914v99.054c.038 16.042 13.049 29.029 29.101 29.029h98.949C198.72 255.969 256 198.679 256 128.004"
      />
      <path
        fill="#3c6eb4"
        d="M165.58 30.307c-33.109 0-60.045 26.935-60.045 60.045v31.87H73.797c-33.109 0-60.045 26.937-60.045 60.046s26.936 60.045 60.045 60.045s60.045-26.937 60.045-60.045v-31.871h31.738c33.109 0 60.046-26.936 60.046-60.045s-26.937-60.045-60.046-60.045m-59.823 151.961c0 17.622-14.337 31.959-31.96 31.959s-31.96-14.337-31.96-31.959c0-17.623 14.337-31.96 31.96-31.96h31.738v.089h.222zm59.823-59.956h-31.738v-.09h-.221v-31.87c0-17.623 14.337-31.96 31.959-31.96s31.96 14.337 31.96 31.96s-14.338 31.96-31.96 31.96"
      />
      <path
        fill="#fff"
        d="M178.851 32.128c-4.66-1.218-8.238-1.786-13.271-1.786c-33.177 0-60.075 26.899-60.075 60.074v31.842h-25.16c-7.845 0-14.185 6.165-14.18 13.996c0 7.782 6.27 13.973 14.032 13.973l20.831.004c2.473 0 4.479 2 4.479 4.469v27.553c-.031 17.491-14.219 31.659-31.71 31.659c-5.925 0-7.392-.776-11.437-.776c-8.497 0-14.182 5.696-14.182 13.528c.002 6.479 5.554 12.049 12.348 13.827c4.66 1.218 8.238 1.787 13.271 1.787c33.177 0 60.075-26.899 60.075-60.075v-31.841h25.16c7.845 0 14.185-6.165 14.18-13.996c0-7.783-6.27-13.973-14.032-13.973l-20.831-.004a4.475 4.475 0 0 1-4.479-4.47V90.366c.031-17.491 14.219-31.659 31.71-31.659c5.925 0 7.392.777 11.437.777c8.497 0 14.182-5.697 14.182-13.528c-.002-6.48-5.554-12.05-12.348-13.828"
      />
    </svg>
  );
}

function NixIcon() {
  return (
    <svg
      className="platform-logo platform-logo-nix"
      width="18"
      height="18"
      viewBox="0 0 128 128"
      aria-hidden="true"
    >
      <path
        fill="#7ebae4"
        fillRule="evenodd"
        d="M50.732 43.771L20.525 96.428l-7.052-12.033l8.14-14.103l-16.167-.042L2 64.237l3.519-6.15l23.013.073l8.27-14.352zm2.318 42.094l60.409.003l-6.827 12.164l-16.205-.045l8.047 14.115l-3.45 6.01l-7.05.008l-11.445-20.097l-16.483-.034zm35.16-23.074l-30.202-52.66L71.888 10l8.063 14.148l8.12-14.072l6.897.002l3.532 6.143l-11.57 20.024l8.213 14.386z"
        clipRule="evenodd"
      />
      <path
        fill="#5277c3"
        fillRule="evenodd"
        d="m39.831 65.463l30.202 52.66l-13.88.131l-8.063-14.148l-8.12 14.072l-6.897-.002l-3.532-6.143l11.57-20.024l-8.213-14.386zm35.08-23.207l-60.409-.003L21.33 30.09l16.204.045l-8.047-14.115l3.45-6.01l7.051-.01l11.444 20.097l16.484.034zm2.357 42.216l30.207-52.658l7.052 12.034l-8.141 14.102l16.168.043L126 64.006l-3.519 6.15l-23.013-.073l-8.27 14.352z"
        clipRule="evenodd"
      />
    </svg>
  );
}

function ArchIcon() {
  return (
    <svg
      className="platform-logo platform-logo-arch"
      width="17"
      height="17"
      viewBox="0 0 256 256"
      aria-hidden="true"
    >
      <path
        fill="#1793d1"
        d="M127.976 0c-11.397 27.936-18.27 46.21-30.959 73.315c7.78 8.245 17.329 17.846 32.837 28.69c-16.673-6.859-28.045-13.746-36.544-20.892C77.07 114.992 51.63 163.25 0 256c40.579-23.422 72.035-37.863 101.35-43.373a74.3 74.3 0 0 1-1.926-17.378l.049-1.3c.644-25.992 14.168-45.98 30.188-44.624c16.02 1.357 28.473 23.542 27.83 49.535c-.122 4.89-.674 9.596-1.638 13.96C184.851 218.49 215.97 232.894 256 256c-7.893-14.529-14.938-27.626-21.666-40.1c-10.598-8.212-21.652-18.9-44.2-30.47c15.498 4.025 26.595 8.67 35.244 13.863C156.973 71.958 151.434 55.038 127.976 0"
      />
    </svg>
  );
}

function Windows11Icon() {
  return (
    <svg
      className="platform-logo platform-logo-windows"
      shapeRendering="geometricPrecision"
      textRendering="geometricPrecision"
      imageRendering="optimizeQuality"
      fillRule="evenodd"
      clipRule="evenodd"
      viewBox="0 0 512 512.02"
      width="16"
      height="16"
      aria-hidden="true"
    >
      <path
        fill="#0078D4"
        fillRule="nonzero"
        d="M0 512.02h242.686V269.335H0V512.02zm0-269.334h242.686V0H0v242.686zm269.314 0H512V0H269.314v242.686zm0 269.334H512V269.335H269.314V512.02z"
      />
    </svg>
  );
}

export default function Hero() {
  const [activeCard, setActiveCard] = useState<number | null>(null);

  return (
    <section className="hero" id="top">
      <div className="container hero-container">
        <div className="hero-top-actions">
          <a
            className="version-link"
            href={LINKS.release}
            target="_blank"
            rel="noreferrer"
          >
            v{VERSION}
          </a>
          <a
            className="github-link"
            href={LINKS.repo}
            target="_blank"
            rel="noreferrer"
          >
            GitHub <span aria-hidden="true">↗</span>
          </a>
          <a
            className="hero-brand-mark"
            href="#top"
            aria-label="ANSImuz home"
          >
            <img
              src="/logo.webp"
              alt="ANSImuz logo"
              width="46"
              height="46"
            />
          </a>
        </div>

        <h1 className="hero-title">
          <span className="hero-title-accent">ANSI</span>muz
          <span className="cursor" aria-hidden="true">
            _
          </span>
        </h1>

        <div className="hero-body">
          <div className="hero-copy">
            <p className="hero-tagline">
              Stream freely. Listen endlessly.
            </p>
            <p className="hero-description">
              Stream your favourite tracks from YouTube Music and Spotify, follow lyrics
              in sync, and manage your queue effortlessly. All without ever leaving
              the terminal.
            </p>
            <div className="hero-actions">
              <a className="button button-primary" href="#download">
                Get ANSImuz <span aria-hidden="true">↓</span>
              </a>
              <a className="button button-secondary" href="#docs">
                Read the docs <span aria-hidden="true">→</span>
              </a>
            </div>
            <dl className="hero-specs">
              <div>
                <dt>Platform</dt>
                <dd
                  className="hero-platform-logos"
                  aria-label="Linux (Fedora, NixOS, Arch Linux) and Windows 11"
                >
                  <span className="platform-badge" title="Linux">
                    <LinuxIcon />
                  </span>
                  <span className="platform-badge" title="Fedora">
                    <FedoraIcon />
                  </span>
                  <span className="platform-badge" title="NixOS">
                    <NixIcon />
                  </span>
                  <span className="platform-badge" title="Arch Linux">
                    <ArchIcon />
                  </span>
                  <span className="platform-badge" title="Windows 11">
                    <Windows11Icon />
                  </span>
                </dd>
              </div>
              <div>
                <dt>License</dt>
                <dd>MIT</dd>
              </div>
              <div>
                <dt>Version</dt>
                <dd>v{VERSION}</dd>
              </div>
            </dl>
          </div>

          <div
            className="hero-screenshots"
            aria-label="ANSImuz terminal interface screenshots"
          >
            <div className="screenshot-deck">
              {SCREENSHOTS.map((s, idx) => {
                const isDimmed = activeCard !== null && activeCard !== idx;
                const isActive = activeCard === idx;
                return (
                  <div
                    key={s.id}
                    className={`deck-card ${s.className}${isDimmed ? ' is-dimmed' : ''}${isActive ? ' is-active' : ''}`}
                    tabIndex={0}
                    role="button"
                    aria-label={s.alt}
                    onMouseEnter={() => setActiveCard(idx)}
                    onMouseLeave={() => setActiveCard(null)}
                    onFocus={() => setActiveCard(idx)}
                    onBlur={() => setActiveCard(null)}
                    onClick={() => setActiveCard(activeCard === idx ? null : idx)}
                  >
                    <img
                      src={s.src}
                      alt={s.alt}
                      width={s.width}
                      height={s.height}
                      loading="eager"
                    />
                  </div>
                );
              })}
            </div>
          </div>
        </div>
      </div>
    </section>
  );
}
